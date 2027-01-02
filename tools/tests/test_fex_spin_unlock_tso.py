import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

PATCH = Path(__file__).resolve().parents[1] / "fex/patches/0077-Frontend-Force-TSO-around-guest-locks-when-TSO-is-disabled.patch"

HARNESS = r"""
#include <array>
#include <cassert>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <optional>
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
  REG_INVALID = 255,
};
}

namespace FEXCore::IR {
enum class IROps {
  OP_ADD,
  OP_OR,
  OP_ANDWITHFLAGS,
  OP_SUB,
  OP_XOR,
  OP_ATOMICFETCHADD,
  OP_ATOMICFETCHOR,
  OP_ATOMICFETCHAND,
  OP_ATOMICFETCHSUB,
  OP_ATOMICFETCHXOR,
};

struct DecodedStub;

class OpDispatchBuilder {
public:
  using OpDispatchPtr = void (OpDispatchBuilder::*)(DecodedStub*);

  template<auto Fn, auto... Args>
  void Bind(DecodedStub*) {}

  void MOVGPROp(DecodedStub*, uint32_t) {}
  void MOVOffsetOp(DecodedStub*) {}
  void SecondaryALUOp(DecodedStub*) {}
  void ALUOp(DecodedStub*, IROps, IROps, unsigned, bool) {}
  void CMPOp(DecodedStub*, unsigned, bool) {}
  void TESTOp(DecodedStub*, unsigned, bool) {}
  void LEAOp(DecodedStub*) {}
  void PUSHREGOp(DecodedStub*) {}
  void PUSHOp(DecodedStub*) {}
  void POPOp(DecodedStub*) {}
  void XCHGOp(DecodedStub*) {}
  void RETOp(DecodedStub*) {}
  void NOPOp(DecodedStub*) {}
  void MOVSOp(DecodedStub*) {}
  void STOSOp(DecodedStub*) {}
  void CMPSOp(DecodedStub*) {}
  void SCASOp(DecodedStub*) {}
  void LODSOp(DecodedStub*) {}
  void XLATOp(DecodedStub*) {}
  void INTOp(DecodedStub*) {}
  void IRETOp(DecodedStub*) {}
  void MULOp(DecodedStub*) {}
};
}

namespace FEXCore::X86Tables {
namespace DecodeFlags {
  constexpr uint32_t FLAG_LOCK = (1 << 2);
  constexpr uint32_t FLAG_FORCE_TSO = (1 << 14);
  constexpr uint32_t FLAG_DECODED_MODRM = (1 << 15);
  constexpr uint32_t FLAG_SIZE_DST_OFF = 19;
  constexpr uint32_t SIZE_MASK = 0b111;
  constexpr uint32_t SIZE_8BIT = 0b001;
  constexpr uint32_t SIZE_16BIT = 0b010;
  constexpr uint32_t SIZE_32BIT = 0b011;
  constexpr uint32_t SIZE_64BIT = 0b100;

  constexpr uint32_t GetSizeDstFlags(uint32_t Flags) {
    return (Flags >> FLAG_SIZE_DST_OFF) & SIZE_MASK;
  }
  constexpr uint32_t GenSizeDstSize(uint32_t Size) {
    return Size << FLAG_SIZE_DST_OFF;
  }
}

union ModRMDecoded {
  uint8_t Hex {};
  struct {
    uint8_t rm  : 3;
    uint8_t reg : 3;
    uint8_t mod : 2;
  };
};

struct DecodedOperand {
  enum class OpType : uint8_t {
    Nothing,
    GPR,
    GPRDirect,
    GPRIndirect,
    GPRIndirectRelocation,
    RIPRelative,
    RIPRelativeRelocation,
    Literal,
    LiteralRelocation,
    LiteralPatchable,
    SIB,
    SIBRelocation,
  };

  bool IsNone() const { return Type == OpType::Nothing; }
  bool IsGPR() const { return Type == OpType::GPR; }
  bool IsGPRDirect() const { return Type == OpType::GPRDirect; }
  bool IsGPRIndirect() const { return Type == OpType::GPRIndirect; }
  bool IsRIPRelative() const { return Type == OpType::RIPRelative; }
  bool IsRIPRelativeRelocation() const { return Type == OpType::RIPRelativeRelocation; }
  bool IsSIB() const { return Type == OpType::SIB; }
  bool IsSIBRelocation() const { return Type == OpType::SIBRelocation; }
  bool IsLiteral() const { return Type == OpType::Literal; }
  uint64_t Literal() const { return Data.Literal.Value; }

  union TypeUnion {
    struct GPRType {
      bool HighBits;
      uint8_t GPR;
      auto operator<=>(const GPRType&) const = default;
    } GPR;
    struct {
      int64_t Displacement;
      uint8_t GPR;
      bool PatchableDisp;
      uint8_t DispOffset;
    } GPRIndirect;
    struct {
      int64_t Value;
      bool PatchableDisp;
      uint8_t DispOffset;
    } RIPLiteral;
    struct {
      uint64_t Value;
      uint8_t Size;
    } Literal;
    struct {
      int64_t Offset;
      uint8_t Scale;
      uint8_t Index;
      uint8_t Base;
      bool PatchableDisp;
      uint8_t DispOffset;
    } SIB;
  } Data {};
  OpType Type {OpType::Nothing};
};

struct X86InstInfo {
  struct {
    IR::OpDispatchBuilder::OpDispatchPtr OpDispatch;
  } OpcodeDispatcher;
};

struct DecodedInst {
  uint64_t PC {};
  DecodedOperand Dest {};
  DecodedOperand Src[3] {};
  const X86InstInfo* TableInfo {};
  uint32_t Flags {};
  uint16_t OP {};
  uint8_t OPRaw {};
  uint8_t ModRM {};
  uint8_t SIB {};
  uint8_t InstSize {};
  int8_t REXIndex {};
};

inline std::array<X86InstInfo, 256> BaseOps {};
inline std::array<X86InstInfo, 64> PrimaryInstGroupOps {};
inline std::array<X86InstInfo, 16> SecondaryOps {};
}

namespace FEXCore::Frontend {
using namespace FEXCore::X86Tables;

class Decoder {
public:
  enum class DecodedBlockStatus {
    SUCCESS,
    INVALID_INST,
  };

  struct DecodedBlocks {
    uint64_t Entry {};
    uint64_t Size {};
    uint64_t NumInstructions {};
    X86Tables::DecodedInst* DecodedInstructions {};
    DecodedBlockStatus BlockStatus {DecodedBlockStatus::SUCCESS};
  };

  struct {
    std::vector<DecodedBlocks> Blocks;
    bool Is64BitMode {};
  } BlockInfo;

  void MarkSpinUnlockStores();
};

@METHOD_BODY@
}

using namespace FEXCore;
using namespace FEXCore::X86Tables;

enum Slot : size_t {
  B_MOV0 = 0,
  B_XOR0 = 1,
  B_SUB0 = 2,
  B_ADD0 = 3,
  B_XCHG = 4,
  B_POP  = 5,
  B_RET  = 6,
  B_NOP  = 7,
  G_MOV1 = 0,
  G_SALU = 1,
  S_BTS  = 0,
  S_MOFF = 1,
};

static void InitTables() {
  BaseOps[B_MOV0].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::Bind<&IR::OpDispatchBuilder::MOVGPROp, 0>;
  BaseOps[B_XOR0].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::Bind<&IR::OpDispatchBuilder::ALUOp, IR::IROps::OP_XOR, IR::IROps::OP_ATOMICFETCHXOR, 0, false>;
  BaseOps[B_SUB0].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::Bind<&IR::OpDispatchBuilder::ALUOp, IR::IROps::OP_SUB, IR::IROps::OP_ATOMICFETCHSUB, 0, false>;
  BaseOps[B_ADD0].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::Bind<&IR::OpDispatchBuilder::ALUOp, IR::IROps::OP_ADD, IR::IROps::OP_ATOMICFETCHADD, 0, false>;
  BaseOps[B_XCHG].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::XCHGOp;
  BaseOps[B_POP].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::POPOp;
  BaseOps[B_RET].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::RETOp;
  BaseOps[B_NOP].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::NOPOp;

  PrimaryInstGroupOps[G_MOV1].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::Bind<&IR::OpDispatchBuilder::MOVGPROp, 1>;
  PrimaryInstGroupOps[G_SALU].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::SecondaryALUOp;

  SecondaryOps[S_BTS].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::MULOp;
  SecondaryOps[S_MOFF].OpcodeDispatcher.OpDispatch = &IR::OpDispatchBuilder::MOVOffsetOp;
}

static DecodedOperand OpGPR(uint8_t r, bool high = false) {
  DecodedOperand o {};
  o.Type = DecodedOperand::OpType::GPR;
  o.Data.GPR.GPR = r;
  o.Data.GPR.HighBits = high;
  return o;
}

static DecodedOperand OpDirect(uint8_t r) {
  DecodedOperand o {};
  o.Type = DecodedOperand::OpType::GPRDirect;
  o.Data.GPR.GPR = r;
  return o;
}

static DecodedOperand OpDisp8(uint8_t r, int8_t disp) {
  DecodedOperand o {};
  o.Type = DecodedOperand::OpType::GPRIndirect;
  o.Data.GPRIndirect.GPR = r;
  o.Data.GPRIndirect.Displacement = disp;
  return o;
}

static DecodedOperand OpSIB(uint8_t base, int64_t off) {
  DecodedOperand o {};
  o.Type = DecodedOperand::OpType::SIB;
  o.Data.SIB.Base = base;
  o.Data.SIB.Index = X86State::REG_INVALID;
  o.Data.SIB.Scale = 1;
  o.Data.SIB.Offset = off;
  return o;
}

static DecodedOperand OpLit(uint64_t v, uint8_t sz = 4) {
  DecodedOperand o {};
  o.Type = DecodedOperand::OpType::Literal;
  o.Data.Literal.Value = v;
  o.Data.Literal.Size = sz;
  return o;
}

static uint8_t MakeModRM(uint8_t mod, uint8_t reg, uint8_t rm) {
  ModRMDecoded m {};
  m.mod = mod;
  m.reg = reg;
  m.rm = rm;
  return m.Hex;
}

static DecodedInst MakeRet() {
  DecodedInst i {};
  i.TableInfo = &BaseOps[B_RET];
  i.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_64BIT);
  return i;
}

static bool HasForceTSO(const DecodedInst& i) {
  return (i.Flags & DecodeFlags::FLAG_FORCE_TSO) != 0;
}

static void RunSingleBlock(std::vector<DecodedInst>& insts) {
  Frontend::Decoder dec;
  dec.BlockInfo.Blocks.push_back({
    .Entry = 0x140001000,
    .Size = insts.size() * 4,
    .NumInstructions = insts.size(),
    .DecodedInstructions = insts.data(),
  });
  dec.MarkSpinUnlockStores();
}

int main() {
  InitTables();

  {
    DecodedInst mov {};
    mov.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    mov.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    mov.ModRM = MakeModRM(0b01, 0, 1);
    mov.Dest = OpDisp8(X86State::REG_RCX, 8);
    mov.Src[0] = OpGPR(X86State::REG_RAX);
    mov.Src[1] = OpLit(0);

    DecodedInst clr {};
    clr.TableInfo = &BaseOps[B_XOR0];
    clr.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
    clr.Dest = OpGPR(X86State::REG_RAX);
    clr.Src[0] = OpGPR(X86State::REG_RAX);

    std::vector<DecodedInst> b {mov, clr, MakeRet()};
    RunSingleBlock(b);
    assert(HasForceTSO(b[0]));
    assert(!HasForceTSO(b[1]));
  }

  {
    DecodedInst mov {};
    mov.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    mov.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_8BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    mov.ModRM = MakeModRM(0b00, 0, 1);
    mov.Dest = OpDirect(X86State::REG_RCX);
    mov.Src[1] = OpLit(0, 1);

    std::vector<DecodedInst> b {mov, MakeRet()};
    RunSingleBlock(b);
    assert(HasForceTSO(b[0]));
  }

  {
    DecodedInst clr {};
    clr.TableInfo = &BaseOps[B_XOR0];
    clr.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
    clr.Dest = OpGPR(X86State::REG_RAX);
    clr.Src[0] = OpGPR(X86State::REG_RAX);

    DecodedInst mov {};
    mov.TableInfo = &BaseOps[B_MOV0];
    mov.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_64BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    mov.ModRM = MakeModRM(0b01, 0, 7);
    mov.Dest = OpDisp8(X86State::REG_RDI, 0x10);
    mov.Src[0] = OpGPR(X86State::REG_RAX);

    std::vector<DecodedInst> b {clr, mov, MakeRet()};
    RunSingleBlock(b);
    assert(HasForceTSO(b[1]));
  }

  {
    DecodedInst arg {};
    arg.TableInfo = &BaseOps[B_MOV0];
    arg.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
    arg.Dest = OpGPR(X86State::REG_RAX);
    arg.Src[0] = OpSIB(X86State::REG_RSP, 4);

    DecodedInst mov {};
    mov.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    mov.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    mov.ModRM = MakeModRM(0b01, 0, 0);
    mov.Dest = OpDisp8(X86State::REG_RAX, 4);
    mov.Src[1] = OpLit(0);

    std::vector<DecodedInst> b {arg, mov, MakeRet()};
    RunSingleBlock(b);
    assert(HasForceTSO(b[1]));
  }

  {
    DecodedInst clr {};
    clr.TableInfo = &BaseOps[B_XOR0];
    clr.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
    clr.Dest = OpGPR(X86State::REG_RAX);
    clr.Src[0] = OpGPR(X86State::REG_RAX);

    DecodedInst moffs {};
    moffs.TableInfo = &SecondaryOps[S_MOFF];
    moffs.OP = 0xA3;
    moffs.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
    moffs.Src[0] = OpLit(0x456780, 4);

    std::vector<DecodedInst> b {clr, moffs, MakeRet()};
    RunSingleBlock(b);
    assert(HasForceTSO(b[1]));
  }

  {
    DecodedInst and0 {};
    and0.TableInfo = &PrimaryInstGroupOps[G_SALU];
    and0.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    and0.ModRM = MakeModRM(0b01, 4, 1);
    and0.Dest = OpDisp8(X86State::REG_RCX, 8);
    and0.Src[1] = OpLit(0);

    std::vector<DecodedInst> b {and0, MakeRet()};
    RunSingleBlock(b);
    assert(HasForceTSO(b[0]));
  }

  {
    DecodedInst mov {};
    mov.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    mov.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    mov.ModRM = MakeModRM(0b01, 0, 3);
    mov.Dest = OpDisp8(X86State::REG_RBX, 8);
    mov.Src[1] = OpLit(0);

    DecodedInst add_sp {};
    add_sp.TableInfo = &PrimaryInstGroupOps[G_SALU];
    add_sp.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_64BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    add_sp.ModRM = MakeModRM(0b11, 0, 4);
    add_sp.Dest = OpGPR(X86State::REG_RSP);
    add_sp.Src[1] = OpLit(0x20);

    DecodedInst pop_rbx {};
    pop_rbx.TableInfo = &BaseOps[B_POP];
    pop_rbx.OPRaw = 0x5B;
    pop_rbx.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_64BIT);
    pop_rbx.Dest = OpGPR(X86State::REG_RBX);

    std::vector<DecodedInst> b {mov, add_sp, pop_rbx, MakeRet()};
    RunSingleBlock(b);
    assert(HasForceTSO(b[0]));
  }

  {
    DecodedInst acq {};
    acq.TableInfo = &SecondaryOps[S_BTS];
    acq.Flags = DecodeFlags::FLAG_LOCK | DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    acq.ModRM = MakeModRM(0b01, 0, 1);
    acq.Dest = OpDisp8(X86State::REG_RCX, 8);
    acq.Src[1] = OpLit(0, 1);

    DecodedInst payload {};
    payload.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    payload.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    payload.ModRM = MakeModRM(0b01, 0, 3);
    payload.Dest = OpDisp8(X86State::REG_RBX, 0x10);
    payload.Src[1] = OpLit(0);

    DecodedInst rel {};
    rel.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    rel.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    rel.ModRM = MakeModRM(0b01, 0, 3);
    rel.Dest = OpDisp8(X86State::REG_RBX, 8);
    rel.Src[1] = OpLit(0);

    DecodedInst tail {};
    tail.TableInfo = &BaseOps[B_NOP];

    std::vector<DecodedInst> b0 {acq};
    std::vector<DecodedInst> b1 {payload, rel, tail};
    Frontend::Decoder dec;
    dec.BlockInfo.Blocks.push_back({.Entry = 0x1000, .Size = 6, .NumInstructions = b0.size(), .DecodedInstructions = b0.data()});
    dec.BlockInfo.Blocks.push_back({.Entry = 0x1010, .Size = 16, .NumInstructions = b1.size(), .DecodedInstructions = b1.data()});
    dec.MarkSpinUnlockStores();
    assert(!HasForceTSO(b1[0]));
    assert(HasForceTSO(b1[1]));
  }

  {
    DecodedInst s0 {};
    s0.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    s0.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    s0.ModRM = MakeModRM(0b00, 0, 1);
    s0.Dest = OpDirect(X86State::REG_RCX);
    s0.Src[1] = OpLit(0);

    DecodedInst s1 = s0;
    s1.ModRM = MakeModRM(0b01, 0, 1);
    s1.Dest = OpDisp8(X86State::REG_RCX, 4);

    std::vector<DecodedInst> b {s0, s1, MakeRet()};
    RunSingleBlock(b);
    assert(!HasForceTSO(b[0]));
    assert(!HasForceTSO(b[1]));
  }

  {
    DecodedInst sp0 {};
    sp0.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    sp0.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
    sp0.Dest = OpSIB(X86State::REG_RSP, 8);
    sp0.Src[1] = OpLit(0);

    DecodedInst bp0 {};
    bp0.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    bp0.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    bp0.ModRM = MakeModRM(0b01, 0, 5);
    bp0.Dest = OpDisp8(X86State::REG_RBP, -8);
    bp0.Src[1] = OpLit(0);

    std::vector<DecodedInst> b1 {sp0, MakeRet()};
    std::vector<DecodedInst> b2 {bp0, MakeRet()};
    RunSingleBlock(b1);
    RunSingleBlock(b2);
    assert(!HasForceTSO(b1[0]));
    assert(HasForceTSO(b2[0]));
  }

  {
    DecodedInst clr8 {};
    clr8.TableInfo = &BaseOps[B_XOR0];
    clr8.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_8BIT);
    clr8.Dest = OpGPR(X86State::REG_RAX);
    clr8.Src[0] = OpGPR(X86State::REG_RAX);

    DecodedInst mov32 {};
    mov32.TableInfo = &BaseOps[B_MOV0];
    mov32.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    mov32.ModRM = MakeModRM(0b01, 0, 1);
    mov32.Dest = OpDisp8(X86State::REG_RCX, 8);
    mov32.Src[0] = OpGPR(X86State::REG_RAX);

    std::vector<DecodedInst> b {clr8, mov32, MakeRet()};
    RunSingleBlock(b);
    assert(!HasForceTSO(b[1]));
  }

  {
    DecodedInst nz {};
    nz.TableInfo = &PrimaryInstGroupOps[G_MOV1];
    nz.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_DECODED_MODRM;
    nz.ModRM = MakeModRM(0b01, 0, 1);
    nz.Dest = OpDisp8(X86State::REG_RCX, 8);
    nz.Src[1] = OpLit(1);

    std::vector<DecodedInst> b {nz, MakeRet()};
    RunSingleBlock(b);
    assert(!HasForceTSO(b[0]));
  }

  // A lock and its release at a 32-bit offset, indexed, and on a global.
  {
    auto lock = [](DecodedOperand op, uint64_t pc) {
      DecodedInst i {};
      i.PC = pc;
      i.InstSize = 8;
      i.TableInfo = &SecondaryOps[S_BTS];
      i.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT) | DecodeFlags::FLAG_LOCK;
      i.Dest = op;
      return i;
    };
    auto unlock = [](DecodedOperand op, uint64_t pc) {
      DecodedInst i {};
      i.PC = pc;
      i.InstSize = 10;
      i.TableInfo = &PrimaryInstGroupOps[G_MOV1];
      i.Flags = DecodeFlags::GenSizeDstSize(DecodeFlags::SIZE_32BIT);
      i.Dest = op;
      i.Src[1] = OpLit(0);
      return i;
    };
    auto indirect = [](uint8_t reg, int64_t disp) {
      DecodedOperand o = OpDisp8(reg, 0);
      o.Data.GPRIndirect.Displacement = disp;
      return o;
    };
    auto global = [](int64_t value) {
      DecodedOperand o {};
      o.Type = DecodedOperand::OpType::RIPRelative;
      o.Data.RIPLiteral.Value = value;
      return o;
    };
    auto run = [](std::vector<DecodedInst>& b, bool is64) {
      Frontend::Decoder dec;
      dec.BlockInfo.Is64BitMode = is64;
      dec.BlockInfo.Blocks.push_back({.Entry = 0x1000, .Size = 32, .NumInstructions = b.size(), .DecodedInstructions = b.data()});
      dec.MarkSpinUnlockStores();
      return HasForceTSO(b[1]);
    };
    DecodedInst nop {};
    nop.TableInfo = &BaseOps[B_NOP];

    std::vector<DecodedInst> disp32 {lock(indirect(X86State::REG_RCX, 0x1200), 0x1000), unlock(indirect(X86State::REG_RBX, 0x1200), 0x1008), nop};
    assert(run(disp32, true));
    std::vector<DecodedInst> indexed {lock(OpSIB(X86State::REG_RCX, 0x40), 0x1000), unlock(OpSIB(X86State::REG_RCX, 0x40), 0x1008), nop};
    assert(run(indexed, true));
    // Both name 0x5000: relative to the next instruction in 64-bit code, absolute in 32-bit code.
    std::vector<DecodedInst> rip {lock(global(0x5000 - 0x1008), 0x1000), unlock(global(0x5000 - 0x1012), 0x1008), nop};
    assert(run(rip, true));
    std::vector<DecodedInst> abs32 {lock(global(0x5000), 0x1000), unlock(global(0x5000), 0x1008), nop};
    assert(run(abs32, false));
    std::vector<DecodedInst> other {lock(global(0x5000), 0x1000), unlock(global(0x6000), 0x1008), nop};
    assert(!run(other, false));
  }

  std::puts("ALL_OK");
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


class FexSpinUnlockTsoTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("g++") or shutil.which("clang++"), "needs a C++ compiler")
    def test_mark_spin_unlock_stores_covers_unlock_shapes_and_rejects_non_unlocks(self):
        sections = file_sections(PATCH.read_text())
        cpp_after = after_lines(sections["FEXCore/Source/Interface/Core/Frontend.cpp"])
        helpers = cpp_after[cpp_after.index("static bool IsStackReg("):cpp_after.index("void Decoder::MarkAtomicExchangeMultiblocks() {")]
        match = re.search(r"void Decoder::MarkSpinUnlockStores\(\) \{.*?\n\}", cpp_after, re.S)
        self.assertIsNotNone(match)

        src = HARNESS.replace("@METHOD_BODY@", helpers + match.group(0))
        with tempfile.TemporaryDirectory() as tmp:
            cpp = Path(tmp) / "harness.cpp"
            exe = Path(tmp) / "harness"
            cpp.write_text(src)
            subprocess.run([shutil.which("g++") or shutil.which("clang++"), "-std=c++20", "-O2", "-Wall", "-Wextra", "-Werror", str(cpp), "-o", str(exe)], check=True)
            out = subprocess.check_output([str(exe)], text=True)
            self.assertEqual(out.strip(), "ALL_OK")


if __name__ == "__main__":
    unittest.main()
