import math
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

PATCH = Path(__file__).resolve().parents[1] / "fex/patches/0068-X87F64-Keep-FPCR-owned-by-MXCSR-and-round-FIST-FRNDI.patch"

HARNESS = r"""
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace FEXCore::Core {
struct CPUState {
  uint16_t FCW;
};
}

enum class OpSize { i8Bit, i16Bit, i32Bit, i64Bit, i128Bit };
enum class RoundMode { Nearest, NegInfinity, PosInfinity, TowardsZero, Host };
enum class MemoryAccessType { DEFAULT, NONTSO };

struct Val {
  uint64_t bits;
  double f64() const {
    double d;
    std::memcpy(&d, &bits, sizeof(d));
    return d;
  }
  static Val from_f64(double d) {
    Val v {};
    std::memcpy(&v.bits, &d, sizeof(d));
    return v;
  }
  static Val from_u64(uint64_t u) { return Val {u}; }
};

using Ref = Val;

struct MockCTX {
  bool IsVectorAtomicTSOEnabled() const { return false; }
};

struct DecodedStub {
  int Dest = 0;
};

struct Builder {
  uint16_t current_fcw = 0x037F;
  OpSize current_size = OpSize::i32Bit;
  Val stack0 {};
  int64_t stored_int = 0;
  MockCTX ctx_obj;
  MockCTX* CTX = &ctx_obj;

  OpSize OpSizeFromSrc(const DecodedStub*) const { return current_size; }
  Ref _ReadStackValue(int) const { return stack0; }
  Ref _LoadContextGPR(OpSize, size_t) const { return Val::from_u64(current_fcw); }

  Ref _Sbfe(OpSize, int width, int lsb, Ref src) const {
    uint64_t mask = (width == 64) ? ~0ULL : ((1ULL << width) - 1ULL);
    uint64_t field = (src.bits >> lsb) & mask;
    int shift = 64 - width;
    int64_t sext = static_cast<int64_t>(field << shift) >> shift;
    return Val::from_u64(static_cast<uint64_t>(sext));
  }

  Ref _VDupFromGPR(OpSize, OpSize, Ref src) const { return src; }

  Ref _Vector_FToI(OpSize, OpSize, Ref src, RoundMode mode) const {
    double x = src.f64();
    double r = 0.0;
    switch (mode) {
    case RoundMode::Nearest: {
      double fl = std::floor(x);
      double diff = x - fl;
      if (diff < 0.5) {
        r = fl;
      } else if (diff > 0.5) {
        r = fl + 1.0;
      } else {
        double up = fl + 1.0;
        r = (std::fmod(std::fabs(fl), 2.0) == 0.0) ? fl : up;
      }
      r = std::copysign(r, x);
      break;
    }
    case RoundMode::NegInfinity:
      r = std::copysign(std::floor(x), std::floor(x) == 0.0 ? x : std::floor(x));
      break;
    case RoundMode::PosInfinity:
      r = std::copysign(std::ceil(x), std::ceil(x) == 0.0 ? x : std::ceil(x));
      break;
    case RoundMode::TowardsZero:
      r = std::copysign(std::trunc(x), x);
      break;
    default:
      break;
    }
    return Val::from_f64(r);
  }

  Ref _VBSL(OpSize, Ref mask, Ref t, Ref f) const {
    return Val::from_u64((t.bits & mask.bits) | (f.bits & ~mask.bits));
  }

  Ref _Vector_FToZS(OpSize, OpSize, Ref src) const {
    return Val::from_u64(static_cast<uint64_t>(static_cast<int64_t>(std::trunc(src.f64()))));
  }

  Ref _Float_ToGPR_ZS(OpSize dst_sz, OpSize, Ref src) const {
    int64_t v = static_cast<int64_t>(std::trunc(src.f64()));
    if (dst_sz == OpSize::i32Bit) v = static_cast<int32_t>(v);
    return Val::from_u64(static_cast<uint64_t>(v));
  }

  void StoreResultFPR_WithOpSize(const DecodedStub*, int, Ref v, OpSize, OpSize) {
    stored_int = static_cast<int64_t>(v.bits);
  }

  void StoreResultGPR_WithOpSize(const DecodedStub*, int, Ref v, OpSize sz, OpSize, MemoryAccessType) {
    if (sz == OpSize::i16Bit) {
      stored_int = static_cast<int16_t>(v.bits);
    } else if (sz == OpSize::i32Bit) {
      stored_int = static_cast<int32_t>(v.bits);
    } else {
      stored_int = static_cast<int64_t>(v.bits);
    }
  }

  int64_t RunFist(uint16_t fcw, double input, bool Truncate, OpSize sz) {
    current_fcw = fcw;
    current_size = sz;
    stack0 = Val::from_f64(input);
    DecodedStub stub;
    DecodedStub* Op = &stub;
    @FIST_BODY@
    return stored_int;
  }

  uint64_t RunFrndint(uint16_t fcw, double input) {
    current_fcw = fcw;
    Builder* IREmit = this;
    Ref St0 = Val::from_f64(input);
    bool ReducedPrecisionMode = true;
    Ref Value {};
    @FRNDINT_BODY@
    return Value.bits;
  }

  Ref _F80Round(Ref s) const { return s; }
};

int main(int, char** argv) {
  Builder b;
  uint16_t fcw = static_cast<uint16_t>(std::strtoul(argv[2], nullptr, 0));
  uint64_t in_bits = std::strtoull(argv[3], nullptr, 16);
  double input;
  std::memcpy(&input, &in_bits, sizeof(input));
  if (std::strcmp(argv[1], "fist") == 0) {
    bool trunc = argv[4][0] == '1';
    int bits = std::atoi(argv[5]);
    OpSize sz = bits == 16 ? OpSize::i16Bit : (bits == 64 ? OpSize::i64Bit : OpSize::i32Bit);
    std::printf("%lld\n", static_cast<long long>(b.RunFist(fcw, input, trunc, sz)));
  } else {
    std::printf("%016llx\n", static_cast<unsigned long long>(b.RunFrndint(fcw, input)));
  }
  return 0;
}
"""


def file_sections(patch_text):
    parts = re.split(r"^diff --git a/(\S+) b/\S+\n", patch_text.split("\n-- \n", 1)[0], flags=re.M)
    return {parts[i]: parts[i + 1] for i in range(1, len(parts), 2)}


def after_lines(section):
    out = []
    for hunk in section.split("\n@@ ")[1:]:
        for line in hunk.splitlines()[1:]:
            if not line.startswith("-"):
                out.append(line[1:])
    return "\n".join(out)


def f64_hex(val):
    import struct
    return struct.pack(">d", val).hex()


def hex_to_f64(text):
    import struct
    return struct.unpack(">d", bytes.fromhex(text.strip()))[0]


class FexX87ReducedPrecisionFpcrTest(unittest.TestCase):
    def test_patch_touches_expected_files_and_adds_no_comments(self):
        text = PATCH.read_text()
        sections = file_sections(text)
        self.assertEqual(
            list(sections),
            [
                "FEXCore/Source/Interface/Core/OpcodeDispatcher/X87.cpp",
                "FEXCore/Source/Interface/Core/OpcodeDispatcher/X87F64.cpp",
                "FEXCore/Source/Interface/IR/Passes/x87StackOptimizationPass.cpp",
                "Source/Steam/AppConfig/Steam_15100_AssassinsCreed_Dx10.exe.json",
                "Source/Steam/AppConfig/Steam_15100_AssassinsCreed_Dx9.exe.json",
            ],
        )
        for app_cfg in (
            "Source/Steam/AppConfig/Steam_15100_AssassinsCreed_Dx10.exe.json",
            "Source/Steam/AppConfig/Steam_15100_AssassinsCreed_Dx9.exe.json",
        ):
            self.assertIn("deleted file mode 100644", sections[app_cfg])
        added = [
            line[1:]
            for line in text.splitlines()
            if line.startswith("+") and not line.startswith("+++ ")
        ]
        self.assertTrue(added)
        for line in added:
            self.assertNotIn("//", line)
            self.assertNotIn("/*", line)

    def test_fcw_writes_no_longer_mutate_host_fpcr(self):
        sections = file_sections(PATCH.read_text())
        for name in ("X87.cpp", "X87F64.cpp"):
            key = f"FEXCore/Source/Interface/Core/OpcodeDispatcher/{name}"
            after = after_lines(sections[key])
            self.assertNotIn("_SetRoundingMode", after)
            self.assertIn("offsetof(FEXCore::Core::CPUState, FCW)", after)

    @unittest.skipUnless(shutil.which("g++"), "needs a C++ compiler")
    def test_fistf64_and_frndint_round_by_fcw_across_all_modes(self):
        sections = file_sections(PATCH.read_text())
        x87f64_after = after_lines(sections["FEXCore/Source/Interface/Core/OpcodeDispatcher/X87F64.cpp"])
        pass_after = after_lines(sections["FEXCore/Source/Interface/IR/Passes/x87StackOptimizationPass.cpp"])

        fist_match = re.search(
            r"const auto Size = OpSizeFromSrc\(Op\);.*?StoreResultGPR_WithOpSize\(.*?\);\n  \}",
            x87f64_after,
            re.S,
        )
        self.assertIsNotNone(fist_match)
        frnd_match = re.search(
            r"if \(ReducedPrecisionMode\) \{.*?IREmit->_F80Round\(St0\);\n        \}",
            pass_after,
            re.S,
        )
        self.assertIsNotNone(frnd_match)

        src_code = (
            HARNESS.replace("@FIST_BODY@", fist_match.group(0))
            .replace("@FRNDINT_BODY@", frnd_match.group(0))
        )
        with tempfile.TemporaryDirectory() as tmp:
            cpp = Path(tmp) / "harness.cpp"
            exe = Path(tmp) / "harness"
            cpp.write_text(src_code)
            subprocess.run(["g++", "-std=c++20", "-O2", "-Wall", "-Wextra", "-Werror", str(cpp), "-o", str(exe)], check=True)

            def run_fist(fcw, value, trunc=False, bits=32):
                out = subprocess.check_output(
                    [str(exe), "fist", hex(fcw), f64_hex(value), "1" if trunc else "0", str(bits)],
                    text=True,
                )
                return int(out.strip())

            def run_frndint(fcw, value):
                out = subprocess.check_output([str(exe), "frndint", hex(fcw), f64_hex(value)], text=True)
                return out.strip(), hex_to_f64(out)

            cases = [
                (-2.5, -2, -3, -2, -2),
                (-1.75, -2, -2, -1, -1),
                (-1.5, -2, -2, -1, -1),
                (-1.25, -1, -2, -1, -1),
                (-0.5, 0, -1, 0, 0),
                (-0.25, 0, -1, 0, 0),
                (0.25, 0, 0, 1, 0),
                (0.5, 0, 0, 1, 0),
                (1.25, 1, 1, 2, 1),
                (1.5, 2, 1, 2, 1),
                (1.75, 2, 1, 2, 1),
                (2.5, 2, 2, 3, 2),
            ]
            fcws = [0x023F, 0x063F, 0x0A3F, 0x0E3F]
            for val, near, neg_inf, pos_inf, zero in cases:
                expected = [near, neg_inf, pos_inf, zero]
                for fcw, want in zip(fcws, expected):
                    for ic_mask in (0, 0x1000):
                        for bits in (16, 32, 64):
                            self.assertEqual(run_fist(fcw | ic_mask, val, trunc=False, bits=bits), want)
                        self.assertEqual(run_fist(fcw | ic_mask, val, trunc=True, bits=32), zero)
                        bits_hex, rounded = run_frndint(fcw | ic_mask, val)
                        self.assertEqual(rounded, float(want))
                        if val < 0 and want == 0:
                            self.assertEqual(bits_hex, "8000000000000000")

            for fcw in fcws:
                bits_hex, rounded = run_frndint(fcw, math.copysign(0.0, -1.0))
                self.assertEqual(rounded, 0.0)
                self.assertEqual(bits_hex, "8000000000000000")


if __name__ == "__main__":
    unittest.main()
