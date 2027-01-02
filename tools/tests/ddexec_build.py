"""libddexec.so built with the options CMakeLists.txt gives it."""

from pathlib import Path
import subprocess

SOURCE = Path(__file__).resolve().parents[2] / "app/src/main/cpp/ddexec/ddexec.c"
BASE = "0x2a03000000"  # DDL_LOADER in tools/nativeguest/layer/layer_abi.h


def build(cc, out):
    clang = "clang" in Path(cc).name
    target = ["--target=aarch64-linux-android29"] if clang else []
    # an NDK has its own kernel headers; a plain clang uses the cross compiler's
    headers = ["-idirafter", "/usr/aarch64-linux-gnu/include"] if clang else []
    base = f"-Wl,--image-base={BASE}" if clang else f"-Wl,-Ttext-segment={BASE}"
    subprocess.run([cc, *target, *headers, "-static", "-no-pie", "-fno-pie", "-O2", "-ffreestanding", "-fno-builtin",
                    "-fno-stack-protector", "-fno-asynchronous-unwind-tables", "-mgeneral-regs-only",
                    "-ffixed-x18", "-ffixed-x28", "-mno-outline-atomics", "-nostdlib", "-Wl,-e,_start",
                    "-Wl,-z,noexecstack", "-Wl,--no-undefined", base, "-Wl,--section-start=.ddl_shared=0x2a03800000",
                    "-Wl,-z,max-page-size=16384",
                    "-o", str(out), str(SOURCE)], check=True)
