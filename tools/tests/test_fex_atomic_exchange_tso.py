import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

PATCH = Path(__file__).resolve().parents[1] / "fex/patches/0069-Frontend-Force-TSO-in-atomic-exchange-multiblocks.patch"

HARNESS = r"""
#include <array>
#include <cassert>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <vector>

namespace FEXCore::X86State {
enum X86Reg : uint8_t {
  REG_RAX = 0,
  REG_RCX = 1,
  REG_RDX = 2,
  REG_RBX = 3,
  REG_RSP = 4,
  REG_RBP = 5,
  REG_RSI = 6,
  REG_RDI = 7,
  REG_R8 = 8,
  REG_R14 = 14,
  REG_INVALID = 255,
};
}

namespace FEXCore::IR {
struct DecodedStub;

class OpDispatchBuilder {
public:
  using OpDispatchPtr = void (OpDispatchBuilder::*)(DecodedStub*);

  void MOVGPROp(DecodedStub*) {}
  void MOVOffsetOp(DecodedStub*) {}
  void ADDGPROp(DecodedStub*) {}
  void LEAOp(DecodedStub*) {}
  void NOPOp(DecodedStub*) {}
  void XCHGOp(DecodedStub*) {}
  void CMPXCHGOp(DecodedStub*) {}
  void CMPXCHGPairOp(DecodedStub*) {}
  void XADDOp(DecodedStub*) {}
  void CALLOp(DecodedStub*) {}
  void JMPOp(DecodedStub*) {}
  void VectorLoadOp(DecodedStub*) {}
};
}

namespace FEXCore::X86Tables {
namespace DecodeFlags {
  constexpr uint32_t FLAG_LOCK = (1 << 2);
  constexpr uint32_t FLAG_FORCE_TSO = (1 << 14);
  constexpr uint32_t FLAG_SIZE_DST_OFF = 19;
  constexpr uint32_t SIZE_MASK = 0b111;
  constexpr uint32_t SIZE_8BIT = 0b001;
  constexpr uint32_t SIZE_16BIT = 0b010;
  constexpr uint32_t SIZE_32BIT = 0b011;
  constexpr uint32_t SIZE_64BIT = 0b100;
  constexpr uint32_t SIZE_128BIT = 0b101;

  constexpr uint32_t GetSizeDstFlags(uint32_t Flags) {
    return (Flags >> FLAG_SIZE_DST_OFF) & SIZE_MASK;
  }
  constexpr uint32_t GenSizeDstSize(uint32_t Size) {
    return Size << FLAG_SIZE_DST_OFF;
  }
}

namespace InstFlags {
  constexpr uint32_t FLAGS_BLOCK_END = (1 << 6);
  constexpr uint32_t FLAGS_CALL = (1 << 7);
}

struct DecodedOperand {
  enum class OpType : uint8_t {
    Nothing,
    GPR,
    GPRDirect,
    GPRIndirect,
    GPRIndirectRelocation,
    SIB,
    SIBRelocation,
    RIPRelative,
    RIPRelativeRelocation,
    Literal,
  };
  OpType Type {OpType::Nothing};
  struct {
    struct { uint8_t GPR; } GPR;
    struct { uint8_t GPR; int64_t Displacement; } GPRIndirect;
    struct { uint8_t Base; uint8_t Index; uint8_t Scale; int64_t Offset; } SIB;
  } Data {};
};

struct X86InstInfo {
  uint32_t Flags {};
  struct {
    FEXCore::IR::OpDispatchBuilder::OpDispatchPtr OpDispatch {};
  } OpcodeDispatcher;
};

struct DecodedInst {
  uint16_t OP {};
  uint32_t Flags {};
  DecodedOperand Dest {};
  std::array<DecodedOperand, 3> Src {};
  const X86InstInfo* TableInfo {};
};
}

namespace FEXCore::Frontend {
using namespace FEXCore;

enum class DecodedBlockStatus {
  SUCCESS,
  INVALID_INST,
};

struct DecodedBlocks {
  DecodedBlockStatus BlockStatus {DecodedBlockStatus::SUCCESS};
  size_t NumInstructions {};
  std::vector<X86Tables::DecodedInst> DecodedInstructions;
};

struct BlockInfoStub {
  std::vector<DecodedBlocks> Blocks;
};

class Decoder {
public:
  BlockInfoStub BlockInfo;
  void MarkAtomicExchangeMultiblocks();
};

__METHOD_IMPL__
}

using namespace FEXCore;
using namespace FEXCore::Frontend;
using namespace FEXCore::X86Tables;
using namespace FEXCore::X86State;

static DecodedOperand OpGPR(uint8_t R) {
  DecodedOperand O {};
  O.Type = DecodedOperand::OpType::GPR;
  O.Data.GPR.GPR = R;
  return O;
}

static DecodedOperand OpDirect(uint8_t R) {
  DecodedOperand O {};
  O.Type = DecodedOperand::OpType::GPRDirect;
  O.Data.GPR.GPR = R;
  return O;
}

static DecodedOperand OpIndirect(uint8_t R, int64_t Disp) {
  DecodedOperand O {};
  O.Type = DecodedOperand::OpType::GPRIndirect;
  O.Data.GPRIndirect.GPR = R;
  O.Data.GPRIndirect.Displacement = Disp;
  return O;
}

static DecodedOperand OpSIB(uint8_t Base, uint8_t Index, int64_t Offset) {
  DecodedOperand O {};
  O.Type = DecodedOperand::OpType::SIB;
  O.Data.SIB.Base = Base;
  O.Data.SIB.Index = Index;
  O.Data.SIB.Scale = 8;
  O.Data.SIB.Offset = Offset;
  return O;
}

static DecodedOperand OpRIP() {
  DecodedOperand O {};
  O.Type = DecodedOperand::OpType::RIPRelative;
  return O;
}

static X86InstInfo MakeInfo(IR::OpDispatchBuilder::OpDispatchPtr Fn, uint32_t Flags = 0) {
  X86InstInfo Info {};
  Info.Flags = Flags;
  Info.OpcodeDispatcher.OpDispatch = Fn;
  return Info;
}

static bool HasForceTSO(const DecodedInst& Inst) {
  return (Inst.Flags & DecodeFlags::FLAG_FORCE_TSO) != 0;
}

int main() {
  const auto InfoMov = MakeInfo(&IR::OpDispatchBuilder::MOVGPROp);
  const auto InfoMovOff = MakeInfo(&IR::OpDispatchBuilder::MOVOffsetOp);
  const auto InfoAdd = MakeInfo(&IR::OpDispatchBuilder::ADDGPROp);
  const auto InfoLea = MakeInfo(&IR::OpDispatchBuilder::LEAOp);
  const auto InfoNop = MakeInfo(&IR::OpDispatchBuilder::NOPOp);
  const auto InfoXchg = MakeInfo(&IR::OpDispatchBuilder::XCHGOp);
  const auto InfoCmpxchg = MakeInfo(&IR::OpDispatchBuilder::CMPXCHGOp);
  const auto InfoCmpxchgPair = MakeInfo(&IR::OpDispatchBuilder::CMPXCHGPairOp);
  const auto InfoXadd = MakeInfo(&IR::OpDispatchBuilder::XADDOp);
  const auto InfoCall = MakeInfo(&IR::OpDispatchBuilder::CALLOp, InstFlags::FLAGS_CALL);
  const auto InfoJmp = MakeInfo(&IR::OpDispatchBuilder::JMPOp, InstFlags::FLAGS_BLOCK_END);
  const auto InfoVec = MakeInfo(&IR::OpDispatchBuilder::VectorLoadOp);

  const uint32_t Sz64 = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_64BIT);
  const uint32_t Sz32 = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
  const uint32_t Sz128 = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_128BIT);

  {
    Decoder D;
    DecodedBlocks B0;
    B0.DecodedInstructions = {
      {0x8B, Sz64, OpGPR(REG_RAX), {OpDirect(REG_RBX)}, &InfoMov},
      {0x89, Sz64, OpIndirect(REG_RSP, 0x38), {OpGPR(REG_RAX)}, &InfoMov},
      {0x8B, Sz64, OpGPR(REG_RAX), {OpIndirect(REG_RBX, 8)}, &InfoMov},
      {0x03, Sz64, OpGPR(REG_RDX), {OpSIB(REG_R14, REG_RAX, 0x40)}, &InfoAdd},
      {0x8B, Sz64, OpGPR(REG_RAX), {OpDirect(REG_RDX)}, &InfoMov},
      {0x8D, Sz64, OpGPR(REG_R14), {OpRIP()}, &InfoLea},
      {0x8B, Sz64, OpGPR(REG_RAX), {OpIndirect(REG_RBP, -8)}, &InfoMov},
      {0x10, Sz128, OpGPR(REG_RAX), {OpDirect(REG_RDI)}, &InfoVec},
      {0xFF, Sz64, {}, {OpRIP()}, &InfoCall},
      {0xFF, Sz64, {}, {OpDirect(REG_RAX)}, &InfoJmp},
      {0x90, Sz64, {}, {}, &InfoNop},
    };
    B0.NumInstructions = B0.DecodedInstructions.size();

    DecodedBlocks B1;
    B1.DecodedInstructions = {
      {0xA1, Sz64, OpGPR(REG_RAX), {}, &InfoMovOff},
      {0xB1, Sz64 | DecodeFlags::FLAG_LOCK, OpDirect(REG_RBX), {OpGPR(REG_RCX)}, &InfoCmpxchg},
    };
    B1.NumInstructions = B1.DecodedInstructions.size();

    D.BlockInfo.Blocks = {B0, B1};
    D.MarkAtomicExchangeMultiblocks();

    const auto& I0 = D.BlockInfo.Blocks[0].DecodedInstructions;
    assert(HasForceTSO(I0[0]));
    assert(!HasForceTSO(I0[1]));
    assert(HasForceTSO(I0[2]));
    assert(HasForceTSO(I0[3]));
    assert(HasForceTSO(I0[4]));
    assert(!HasForceTSO(I0[5]));
    assert(!HasForceTSO(I0[6]));
    assert(!HasForceTSO(I0[7]));
    assert(!HasForceTSO(I0[8]));
    assert(!HasForceTSO(I0[9]));
    assert(!HasForceTSO(I0[10]));

    const auto& I1 = D.BlockInfo.Blocks[1].DecodedInstructions;
    assert(HasForceTSO(I1[0]));
    assert(!HasForceTSO(I1[1]));
  }

  {
    Decoder D;
    DecodedBlocks B;
    B.DecodedInstructions = {
      {0x8B, Sz64, OpGPR(REG_RAX), {OpDirect(REG_RSI)}, &InfoMov},
      {0xC7, Sz64 | DecodeFlags::FLAG_LOCK, OpDirect(REG_RSI), {}, &InfoCmpxchgPair},
    };
    B.NumInstructions = B.DecodedInstructions.size();
    D.BlockInfo.Blocks = {B};
    D.MarkAtomicExchangeMultiblocks();
    assert(HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[0]));
    assert(!HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[1]));
  }

  {
    Decoder D;
    DecodedBlocks B;
    B.DecodedInstructions = {
      {0x87, Sz64, OpDirect(REG_RBX), {OpGPR(REG_RAX)}, &InfoXchg},
      {0x89, Sz64, OpDirect(REG_RAX), {OpGPR(REG_RDI)}, &InfoMov},
      {0x89, Sz64, OpIndirect(REG_RSP, 0x10), {OpGPR(REG_RDI)}, &InfoMov},
    };
    B.NumInstructions = B.DecodedInstructions.size();
    D.BlockInfo.Blocks = {B};
    D.MarkAtomicExchangeMultiblocks();
    assert(!HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[0]));
    assert(HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[1]));
    assert(!HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[2]));
  }

  {
    Decoder D;
    DecodedBlocks B;
    B.DecodedInstructions = {
      {0x87, Sz64, OpGPR(REG_RAX), {OpGPR(REG_RCX)}, &InfoXchg},
      {0x87, Sz64, OpIndirect(REG_RSP, 8), {OpGPR(REG_RCX)}, &InfoXchg},
      {0x8B, Sz64, OpGPR(REG_RDX), {OpDirect(REG_RBX)}, &InfoMov},
    };
    B.NumInstructions = B.DecodedInstructions.size();
    D.BlockInfo.Blocks = {B};
    D.MarkAtomicExchangeMultiblocks();
    assert(!HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[2]));
  }

  {
    Decoder D;
    DecodedBlocks B;
    B.DecodedInstructions = {
      {0xC1, Sz32 | DecodeFlags::FLAG_LOCK, OpDirect(REG_RCX), {OpGPR(REG_RAX)}, &InfoXadd},
      {0x8B, Sz64, OpGPR(REG_RDX), {OpDirect(REG_RBX)}, &InfoMov},
    };
    B.NumInstructions = B.DecodedInstructions.size();
    D.BlockInfo.Blocks = {B};
    D.MarkAtomicExchangeMultiblocks();
    assert(!HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[1]));
  }

  {
    Decoder D;
    DecodedBlocks B;
    B.DecodedInstructions = {
      {0xB1, Sz64, OpDirect(REG_RBX), {OpGPR(REG_RCX)}, &InfoCmpxchg},
      {0x8B, Sz64, OpGPR(REG_RDX), {OpDirect(REG_RSI)}, &InfoMov},
    };
    B.NumInstructions = B.DecodedInstructions.size();
    D.BlockInfo.Blocks = {B};
    D.MarkAtomicExchangeMultiblocks();
    assert(!HasForceTSO(D.BlockInfo.Blocks[0].DecodedInstructions[1]));
  }

  {
    Decoder D;
    DecodedBlocks Bad;
    Bad.BlockStatus = DecodedBlockStatus::INVALID_INST;
    Bad.DecodedInstructions = {
      {0xB1, Sz64 | DecodeFlags::FLAG_LOCK, OpDirect(REG_RBX), {OpGPR(REG_RCX)}, &InfoCmpxchg},
    };
    Bad.NumInstructions = 1;
    DecodedBlocks Good;
    Good.DecodedInstructions = {
      {0x8B, Sz64, OpGPR(REG_RDX), {OpDirect(REG_RSI)}, &InfoMov},
    };
    Good.NumInstructions = 1;
    D.BlockInfo.Blocks = {Bad, Good};
    D.MarkAtomicExchangeMultiblocks();
    assert(!HasForceTSO(D.BlockInfo.Blocks[1].DecodedInstructions[0]));
  }

  std::puts("OK");
  return 0;
}
"""


def extract_method(patch_text: str) -> str:
    added = []
    in_fn = False
    for line in patch_text.splitlines():
        if line.startswith("+void Decoder::MarkAtomicExchangeMultiblocks() {"):
            in_fn = True
        if in_fn:
            if not line.startswith("+"):
                break
            added.append(line[1:])
            if line == "+}":
                break
    return "\n".join(added)


class FexAtomicExchangeTsoTest(unittest.TestCase):
    def test_patch_scope_and_diskcache_bump(self) -> None:
        text = PATCH.read_text()
        files = re.findall(r"^\+\+\+ b/(.+)$", text, re.MULTILINE)
        self.assertEqual(
            files,
            [
                "FEXCore/Source/Interface/Core/DiskCache.h",
                "FEXCore/Source/Interface/Core/Frontend.cpp",
                "FEXCore/Source/Interface/Core/Frontend.h",
            ],
        )
        self.assertIn("-  static constexpr uint16_t FormatVersion = 0x8000 | (2 << 8) | 52;", text)
        self.assertIn("+  static constexpr uint16_t FormatVersion = 0x8000 | (3 << 8) | 52;", text)
        self.assertIn("+  if (!CTX->IsAtomicTSOEnabled()) {\n+    MarkAtomicExchangeMultiblocks();\n+  }", text)

    def test_no_comments_added(self) -> None:
        text = PATCH.read_text()
        in_hunk = False
        for line in text.splitlines():
            if line.startswith("@@ "):
                in_hunk = True
                continue
            if line.startswith("diff --git "):
                in_hunk = False
                continue
            if in_hunk and line.startswith("+") and not line.startswith("+++"):
                stripped = line[1:].lstrip()
                self.assertFalse(stripped.startswith("//") or stripped.startswith("/*"), line)

    def test_mark_atomic_exchange_multiblocks_behavior(self) -> None:
        compiler = shutil.which("g++") or shutil.which("clang++")
        if not compiler:
            self.skipTest("no C++ compiler available")
        method = extract_method(PATCH.read_text())
        self.assertTrue(method.startswith("void Decoder::MarkAtomicExchangeMultiblocks()"))
        source = HARNESS.replace("__METHOD_IMPL__", method)
        with tempfile.TemporaryDirectory() as tmp:
            cpp = Path(tmp) / "test.cpp"
            exe = Path(tmp) / "test_bin"
            cpp.write_text(source)
            subprocess.run([compiler, "-std=c++20", "-Wall", "-Wextra", "-Werror", str(cpp), "-o", str(exe)], check=True)
            res = subprocess.run([str(exe)], capture_output=True, text=True, check=True)
            self.assertEqual(res.stdout.strip(), "OK")


if __name__ == "__main__":
    unittest.main()
