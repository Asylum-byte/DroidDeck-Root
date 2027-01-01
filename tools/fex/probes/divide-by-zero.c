/* A Windows program for both FEX modules: <arch>-w64-mingw32-clang -O1 -o divide.exe divide-by-zero.c, arch i686 and x86_64.
 * It writes divide.log beside itself. Every line except TIME must match a run on real Windows. */
#include <windows.h>
#include <stdio.h>
#include <stdint.h>

static FILE *out;
static volatile int hits; static DWORD code; static uintptr_t at, ax, dx, skip;
static BYTE *block;

static LONG CALLBACK veh(EXCEPTION_POINTERS *e)
{
    uintptr_t ip = (uintptr_t)e->ExceptionRecord->ExceptionAddress;
    if (ip < (uintptr_t)block || ip >= (uintptr_t)block + 4096) return EXCEPTION_CONTINUE_SEARCH;
    hits++; code = e->ExceptionRecord->ExceptionCode; at = ip - (uintptr_t)block;
#ifdef _WIN64
    ax = e->ContextRecord->Rax; dx = e->ContextRecord->Rdx; if (e->ContextRecord->Rip != ip) at |= 0x1000;
    e->ContextRecord->Rip = ip + skip;
#else
    ax = e->ContextRecord->Eax; dx = e->ContextRecord->Edx; if (e->ContextRecord->Eip != ip) at |= 0x1000;
    e->ContextRecord->Eip = ip + skip;
#endif
    return EXCEPTION_CONTINUE_EXECUTION;
}

typedef struct { uintptr_t a, d, c; } regs;

/* runs "<op> cx" with ax, dx, cx loaded; the instruction sits after two others so its address matters */
static void build(const BYTE *op, int len)
{
    int n = 0;
#ifdef _WIN64
    static const BYTE in[] = { 0x53, 0x48, 0x89, 0xcb, 0x48, 0x8b, 0x03, 0x48, 0x8b, 0x53, 0x08, 0x48, 0x8b, 0x4b, 0x10 }; /* push rbx; rbx=rcx; load */
    static const BYTE ou[] = { 0x48, 0x89, 0x03, 0x48, 0x89, 0x53, 0x08, 0x5b, 0xc3 };
#else
    static const BYTE in[] = { 0x53, 0x8b, 0x5c, 0x24, 0x08, 0x8b, 0x03, 0x8b, 0x53, 0x04, 0x8b, 0x4b, 0x08 };
    static const BYTE ou[] = { 0x89, 0x03, 0x89, 0x53, 0x04, 0x5b, 0xc3 };
#endif
    memcpy(block, in, sizeof in); n = sizeof in;
    memcpy(block + n, op, len); n += len; skip = len;
    memcpy(block + n, ou, sizeof ou);
    FlushInstructionCache(GetCurrentProcess(), block, 64);
}

static void one(const char *name, const BYTE *op, int len, regs r, uintptr_t mask)
{
    regs in = r;
    build(op, len); hits = 0; code = 0; at = 0;
    ((void (*)(regs *))block)(&r);
    if (hits) fprintf(out, "%-22s caught %d code %08lx at +%lu registers %s\n", name, hits, code, (unsigned long)at,
                      ax == in.a && dx == in.d ? "kept" : "CHANGED");
    else fprintf(out, "%-22s a %llx d %llx\n", name, (unsigned long long)(r.a & mask), (unsigned long long)(r.d & mask));
    fflush(out);
}

int main(int argc, char **argv)
{
    static const struct { const char *name; BYTE op[3]; int len; int bits; } ops[] = {
        { "div8", { 0xf6, 0xf1 }, 2, 8 }, { "idiv8", { 0xf6, 0xf9 }, 2, 8 },
        { "div16", { 0x66, 0xf7, 0xf1 }, 3, 16 }, { "idiv16", { 0x66, 0xf7, 0xf9 }, 3, 16 },
        { "div32", { 0xf7, 0xf1 }, 2, 32 }, { "idiv32", { 0xf7, 0xf9 }, 2, 32 },
#ifdef _WIN64
        { "div64", { 0x48, 0xf7, 0xf1 }, 3, 64 }, { "idiv64", { 0x48, 0xf7, 0xf9 }, 3, 64 },
#endif
    };
    char path[MAX_PATH], *p, name[40]; int i, k;
    LARGE_INTEGER f, t0, t1; unsigned long long sum = 0; volatile unsigned d = 7;
    GetModuleFileNameA(0, path, sizeof path); p = strrchr(path, '.'); strcpy(p, ".log"); out = fopen(path, "w");
    block = VirtualAlloc(0, 4096, MEM_COMMIT, PAGE_EXECUTE_READWRITE);
    AddVectoredExceptionHandler(1, veh);
    for (i = 0; i < (int)(sizeof ops / sizeof *ops); i++) {
        uintptr_t m = ops[i].bits >= 32 ? (uintptr_t)-1 : 0xffff;
        regs z = { 100, 0, 0 }, dirty = { 100, 0, (uintptr_t)0xabcd0000u }, ok = { 1000, 0, 9 }, high = { 5, 1, 9 }, neg = { (uintptr_t)-1000, (uintptr_t)-1, 9 };
        sprintf(name, "%s by 0", ops[i].name); one(name, ops[i].op, ops[i].len, z, m);
        if (ops[i].bits < 32) { sprintf(name, "%s by 0, dirty", ops[i].name); one(name, ops[i].op, ops[i].len, dirty, m); }
        if (ops[i].bits == 8) { ok.a = 100; neg.a = (uintptr_t)-100; }
        sprintf(name, "%s by 9", ops[i].name); one(name, ops[i].op, ops[i].len, ok, m);
        sprintf(name, "%s high by 9", ops[i].name); one(name, ops[i].op, ops[i].len, high, m);
        if (ops[i].name[0] == 'i') { sprintf(name, "%s negative", ops[i].name); one(name, ops[i].op, ops[i].len, neg, m); }
    }
    for (k = 0, i = 0; i < 20000; i++) { regs z = { 100, 0, 0 }; hits = 0; ((void (*)(regs *))block)(&z); k += hits; }
    fprintf(out, "by 0 x20000            caught %d\n", k);
    QueryPerformanceFrequency(&f); QueryPerformanceCounter(&t0);
    for (i = 1; i < 300000000; i++) sum += (unsigned)(i ^ 0x5a5a5a5a) / d;
    QueryPerformanceCounter(&t1);
    fprintf(out, "sum %llu\nTIME 300M divides %lld ms\nALL DONE\n", sum, (t1.QuadPart - t0.QuadPart) * 1000 / f.QuadPart);
    fclose(out);
    return 0;
}
