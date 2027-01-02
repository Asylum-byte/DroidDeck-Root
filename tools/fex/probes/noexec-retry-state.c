#include <windows.h>
#include <stdio.h>
#include <string.h>

#ifdef THREAD_DATA
static __thread volatile unsigned char thread_data[64] = {1, 2, 3, 4, 5, 6, 7, 8};
extern ULONG _tls_index;
#endif
static FILE *out;
static unsigned char *page;
static DWORD code;
static ULONG_PTR kind, address;
static int hits, unlock, failed;

static unsigned char *thread_block(void)
{
#ifdef THREAD_DATA
    void **slots;
    thread_data[63] = 9;
    __asm__("movq %%gs:0x58, %0" : "=r"(slots));
    return slots[_tls_index];
#else
    return NULL;
#endif
}

static LONG CALLBACK on_fault(EXCEPTION_POINTERS *e)
{
    DWORD old;
    if (++hits > 1000) {
        fprintf(out, "FAIL endless\n");
        fflush(out);
        TerminateProcess(GetCurrentProcess(), 9);
    }
    code = e->ExceptionRecord->ExceptionCode;
    kind = e->ExceptionRecord->ExceptionInformation[0];
    address = e->ExceptionRecord->ExceptionInformation[1];
    if (unlock) {
        VirtualProtect(page, 4096, PAGE_EXECUTE_READ, &old);
    } else {
        e->ContextRecord->Rip = *(ULONG_PTR *)e->ContextRecord->Rsp;
        e->ContextRecord->Rsp += 8;
        e->ContextRecord->Rax = 77;
    }
    return EXCEPTION_CONTINUE_EXECUTION;
}

static void check(const char *name, DWORD protection, int unlocks)
{
    static const unsigned char body[] = {0xb8, 42, 0, 0, 0, 0xc3};
    unsigned char before[80] = {0}, *block = thread_block();
    DWORD old;
    int value, intact;
    page = VirtualAlloc(NULL, 4096, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    memcpy(page, body, sizeof(body));
    VirtualProtect(page, 4096, protection, &old);
    if (block) memcpy(before, block, sizeof(before));
    hits = 0;
    unlock = unlocks;
    value = ((int (*)(void))page)();
    intact = !block || !memcmp(before, block, sizeof(before));
    if (value != (unlocks ? 42 : 77) || hits != 1 || code != EXCEPTION_ACCESS_VIOLATION || kind != 8 || address != (ULONG_PTR)page || !intact) failed = 1;
    fprintf(out, "%s %s value %d hits %d code %lx kind %llu thread data %s\n", failed ? "FAIL" : "PASS", name, value, hits, code,
            (unsigned long long)kind, intact ? "intact" : "CHANGED");
    fflush(out);
}

static DWORD WINAPI second_thread(void *unused)
{
    check("second thread", PAGE_NOACCESS, 1);
    return 0;
}

int main(int argc, char **argv)
{
    HANDLE thread;
    out = fopen(argc > 1 ? argv[1] : "noexec.log", "w");
    if (!out) return 2;
    AddVectoredExceptionHandler(1, on_fault);
    check("skipped", PAGE_READWRITE, 0);
    check("read-write", PAGE_READWRITE, 1);
    check("no-access", PAGE_NOACCESS, 1);
    check("read-only", PAGE_READONLY, 1);
    thread = CreateThread(NULL, 0, second_thread, NULL, 0, NULL);
    if (!thread || WaitForSingleObject(thread, 20000) != WAIT_OBJECT_0) {
        fprintf(out, "FAIL second thread did not finish\n");
        fflush(out);
        TerminateProcess(GetCurrentProcess(), 8);
    }
    fclose(out);
    return failed;
}
