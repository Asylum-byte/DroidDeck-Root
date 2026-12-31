// What the program loader (libddexec.so) and the preloaded hook agree on when the system call layer is on.
//
// The loader stays in the process at a fixed address and has the kernel hand it the system calls that
// are made from outside [DDL_BASE, DDL_BASE + DDL_WINDOW). The hook's C library is placed inside that
// window, so its calls, which the hook's wrappers have already dealt with, are not touched.

#ifndef DDNATV_LAYER_ABI_H
#define DDNATV_LAYER_ABI_H

#include <stdint.h>

// The kernel puts a program's heap at a random place in the gigabyte above the loader, so nothing else goes there.
#define DDL_BASE 0x2a00000000ul
#define DDL_WINDOW 0x04000000ul
#define DDL_LIBC DDL_BASE
#define DDL_LIBC_SLOT 0x00400000ul    // one for each library ld.so puts there (layer_is_own)
#define DDL_LIBC_SLOTS 11
#define DDL_LOADER (DDL_BASE + 0x03000000ul)   // these two are also in ddexec's link options (CMakeLists.txt)
#define DDL_SHARED (DDL_LOADER + 0x00800000ul) // struct ddl_shared
#define DDL_LDSO 0x29f0000000ul                // outside of the window: ld.so's calls are to be trapped
#define DDL_LDSO_SIZE 0x00400000ul

#define DDL_AUXV 0x64646c31ul         // AT_*: the address of struct ddl_shared
// The clock filter of a restored session (hook/clockshift.c): its traps, and the mark that lets a call through
#define DDL_CLOCK_TRAP 0x44c5
#define DDL_CLOCK_MARK 0x000044c55ca1ab1eull
#define DDL_VERSION 0x6c640001u
#define DDL_TRAP 0x6464u              // SECCOMP_RET_DATA of the layer's filter; Android's has 0
#define DDL_NR_PROBE 42               // nfsservctl, which no kernel has: tells whether the filter is on

struct ddl_shared {
    uint32_t version;
    uint32_t on;                      // the program runs under the layer
    // Set by the hook. call() makes one trapped call as the hook's wrappers do and returns what the
    // kernel would (a value or -errno); sigsys() has every other SIGSYS.
    long (*call)(long nr, const uint64_t *args);
    void (*sigsys)(int sig, void *info, void *context);
    void (*forked)(void);             // for the hook: in the child of a fork() it wrapped
    // For ddsnap, in a process it has put back: the filter again, for the threads it starts afterwards, and
    // a call that the filter lets pass.
    int64_t (*install)(void);
    int64_t (*raw)(int64_t nr, int64_t a, int64_t b, int64_t c, int64_t d, int64_t e, int64_t f);
    void (*leave)(void);              // rt_sigreturn on the frame at sp, for a thread it has put back
};

#endif
