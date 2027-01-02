import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

PATCH = Path(__file__).resolve().parents[1] / "fex/patches/0078-X87F64-Leave-FPCR-to-MXCSR-and-round-x87-by-FCW.patch"
PASS = "FEXCore/Source/Interface/IR/Passes/x87StackOptimizationPass.cpp"
F64 = "FEXCore/Source/Interface/Core/OpcodeDispatcher/X87F64.cpp"
JIT = "FEXCore/Source/Interface/Core/JIT/MiscOps.cpp"

# The emitter calls of the two JIT ops, run on plain integers.
HARNESS = r"""
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>

static uint64_t FPCR;
static int Writes;

static uint32_t Reverse(uint32_t v) {
  uint32_t r = 0;
  for (int i = 0; i < 32; ++i) {
    r |= ((v >> i) & 1) << (31 - i);
  }
  return r;
}

static uint64_t Push(uint32_t FCW) {
  uint64_t TMP1 = 0, Dest = 0;
@PUSH@
  return Dest;
}

static void Pop(uint64_t Saved) {
  uint64_t TMP1 = 0;
@POP@
}

int main() {
  // x86 RC: nearest, down, up, zero. FPCR.RMode: nearest 0, up 1, down 2, zero 3.
  const uint64_t Mode[4] = {0, 2, 1, 3};
  for (int RC = 0; RC < 4; ++RC) {
    for (uint64_t Host = 0; Host < 4; ++Host) {
      for (uint32_t Other : {0x033Fu, 0x123Fu}) {
        const uint64_t Before = (Host << 22) | (1ULL << 24) | 1;
        FPCR = Before;
        Writes = 0;
        const uint64_t Saved = Push(Other | (RC << 10));
        assert(Saved == Before);
        assert(FPCR == ((Before & ~(3ULL << 22)) | (Mode[RC] << 22)));
        assert(Writes == (Mode[RC] != Host));
        Pop(Saved);
        assert(FPCR == Before);
        assert(Writes == 2 * (Mode[RC] != Host));
      }
    }
  }
  std::puts("OK");
}
"""


def sections(text):
    parts = re.split(r"^diff --git a/(\S+) b/\S+\n", text, flags=re.M)
    return {parts[i]: parts[i + 1] for i in range(1, len(parts), 2)}


def lines(section, prefix):
    return "\n".join(line[1:] for line in section.splitlines() if line.startswith(prefix) and not line.startswith(prefix * 3))


def body(jit, name):
    text = re.search(rf"DEF_OP\({name}\) \{{\n(.*?)\n\}}", jit, re.S).group(1)
    text = "\n".join(line for line in text.splitlines()
                     if not re.match(r"\s*(auto |//|ARMEmitter::ForwardLabel)", line))
    text = re.sub(r"\(void\)cbz\(ARMEmitter::Size::i64Bit, TMP1, &Done\);", "if (TMP1 != 0) {", text)
    text = text.replace("(void)Bind(&Done);", "}")
    text = re.sub(r"rbit\([^,]+, TMP1, GetReg\(Op->FCW\)\);", "TMP1 = Reverse(FCW);", text)
    text = re.sub(r"lsr\([^,]+, TMP1, TMP1, (\d+)\);", r"TMP1 = static_cast<uint32_t>(TMP1) >> \1;", text)
    text = re.sub(r"mrs\((\w+), [^)]*FPCR\);", r"\1 = FPCR;", text)
    text = re.sub(r"msr\([^,]*FPCR, (\w+)\);", r"FPCR = \1; ++Writes;", text)
    text = re.sub(r"eor\([^,]+, (\w+), (\w+), (\w+), ARMEmitter::ShiftType::LSR, (\d+)\);", r"\1 = \2 ^ (\3 >> \4);", text)
    text = re.sub(r"eor\([^,]+, (\w+), (\w+), (\w+), ARMEmitter::ShiftType::LSL, (\d+)\);", r"\1 = \2 ^ (\3 << \4);", text)
    text = re.sub(r"eor\([^,]+, (\w+), (\w+), (\w+)\);", r"\1 = \2 ^ \3;", text)
    return re.sub(r"ubfx\([^,]+, (\w+), (\w+), (\d+), (\d+)\);", r"\1 = (\2 >> \3) & ((1ULL << \4) - 1);", text)


class FexX87RoundingTest(unittest.TestCase):
    def test_fcw_writes_leave_fpcr_alone(self):
        patch = sections(PATCH.read_text())
        for section in patch.values():
            self.assertNotIn("_SetRoundingMode", lines(section, "+"))
        removed = "".join(lines(section, "-") for section in patch.values())
        self.assertEqual(removed.count("_SetRoundingMode("), 4)

    def test_every_rounding_operation_restores_fpcr(self):
        patch = sections(PATCH.read_text())
        arithmetic = lines(patch[PASS], "+")
        # Square root, binary operations, the m32 store and FRNDINT. The first match is the helper itself.
        self.assertEqual(arithmetic.count("PushX87Rounding()"), 5)
        self.assertEqual(arithmetic.count("_PopX87RoundingMode("), 4)
        conversions = lines(patch[F64], "+")
        self.assertEqual(conversions.count("_PushX87RoundingMode("), 3)
        self.assertEqual(conversions.count("_PopX87RoundingMode("), 3)

    @unittest.skipUnless(shutil.which("g++") or shutil.which("clang++"), "needs a C++ compiler")
    def test_jit_ops_switch_to_fcw_rounding_and_back(self):
        jit = lines(sections(PATCH.read_text())[JIT], "+")
        source = HARNESS.replace("@PUSH@", body(jit, "PushX87RoundingMode")).replace("@POP@", body(jit, "PopX87RoundingMode"))
        with tempfile.TemporaryDirectory() as tmp:
            cpp = Path(tmp) / "harness.cpp"
            exe = Path(tmp) / "harness"
            cpp.write_text(source)
            subprocess.run([shutil.which("g++") or shutil.which("clang++"), "-std=c++20", "-O2", str(cpp), "-o", str(exe)], check=True)
            self.assertEqual(subprocess.check_output([str(exe)], text=True).strip(), "OK")


if __name__ == "__main__":
    unittest.main()
