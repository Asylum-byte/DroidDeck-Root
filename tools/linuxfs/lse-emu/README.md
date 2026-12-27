# LSE-Emu

`lse_emu.c` is a copy of [SildurFX/LSE-Emu](https://github.com/SildurFX/LSE-Emu) at commit
`8bc9548ac6fd24a8d506b266b17ba8d0e71a9b01` (GPL-3.0-or-later) with two fixes, listed in
`docs/arm-v8.0-steam-client.md` under "Fixes over upstream": NZCV kept across the min/max
stubs, and a store-back on `CASP` mismatches so the returned pair is atomic. Carry them forward
until upstream has them.

It is an `LD_PRELOAD` library that emulates the ARMv8.1 LSE atomic instructions (and `LDAPR`)
on ARMv8.0 CPUs. A SIGILL handler performs each trapped instruction with an LL/SC loop. A GNU
IFUNC resolver installs a minimal early handler on CPUs without LSE before dependency
constructors, covering LSE instructions executed before the preload constructor. The early handler
is removed after initialization unless `LSE_EMU=1` is set. With `LSE_EMU_PATCH=1` the first trap at an
`LDAPR` site writes a stub nearby and replaces the instruction with a branch to it, so later runs do not
trap. Every other form keeps trapping, because its stub would save registers on the guest stack, and
`LSE_EMU_LOG` lists those sites as `trap-only`, or as `unsupported-form` when no stub exists for them.
The log is optional and lists, per process, at most 256 `trap-only` sites and 256 sites for all the
other reasons except `patched`; further sites trap without a log line.
Patching is off by default. It is restricted to private file-backed executable mappings whose
live file and offset still match the original mapping. Leave patching off for programs that
can remap executable pages concurrently: checking the mapping cannot lock it against a remap.

The session stages it as `/usr/local/lib/droiddeck-lse/liblse_emu.so` and only lists it in
`/etc/ld.so.preload` when `/proc/cpuinfo` has no `atomics` flag. See
`docs/arm-v8.0-steam-client.md` for why.

To update, copy `lse_emu.c` from a newer upstream commit and change the commit above.
