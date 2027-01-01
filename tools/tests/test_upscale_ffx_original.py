"""FidelityFX calls the upscale bridge does not implement (frame generation) must reach the game's own DLL."""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

BRIDGES = Path(__file__).resolve().parents[2] / 'tools/upscale/bridges'

WINDOWS_H = r'''
#pragma once
#include <stdint.h>
#include <string.h>
#include <wchar.h>
#define __declspec(x)
#define WINAPI
#define TRUE 1
#define FALSE 0
#define MAX_PATH 260
#define S_OK 0
#define GENERIC_READ 1
#define FILE_SHARE_READ 1
#define OPEN_EXISTING 3
#define FILE_BEGIN 0
#define INVALID_HANDLE_VALUE ((HANDLE)-1)
#define GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS 4
#define GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT 2
#define SRWLOCK_INIT 0
typedef int BOOL, SRWLOCK;
typedef unsigned long DWORD;
typedef uint32_t UINT32;
typedef uint64_t UINT64;
typedef void *HANDLE, *HMODULE, *HINSTANCE, *LPVOID, *FARPROC;
typedef const wchar_t *LPCWSTR;
static int locked;
static void AcquireSRWLockExclusive(SRWLOCK *l) { *l = 1; locked++; }
static void ReleaseSRWLockExclusive(SRWLOCK *l) { *l = 0; locked--; }
static void AcquireSRWLockShared(SRWLOCK *l) { *l = 1; locked++; }
static void ReleaseSRWLockShared(SRWLOCK *l) { *l = 0; locked--; }
static DWORD GetLastError(void) { return 0; }
static int GetModuleHandleExW(DWORD f, LPCWSTR a, HMODULE *m) { (void)f; (void)a; *m = (HMODULE)1; return 1; }
static DWORD GetModuleFileNameW(HMODULE m, wchar_t *p, DWORD n) {
    (void)m; (void)n; wcscpy(p, L"S:\\Game\\amd_fidelityfx_dx12.dll"); return (DWORD)wcslen(p);
}
static DWORD GetTempPathW(DWORD n, wchar_t *p) { (void)n; wcscpy(p, L"C:\\Temp\\"); return (DWORD)wcslen(p); }
static const char *game_file_signature = "";
static HANDLE CreateFileW(LPCWSTR p, DWORD a, DWORD s, void *x, DWORD d, DWORD f, HANDLE t) {
    (void)p; (void)a; (void)s; (void)x; (void)d; (void)f; (void)t; return (HANDLE)2;
}
static DWORD SetFilePointer(HANDLE h, long o, long *hi, DWORD from) { (void)h; (void)hi; (void)from; return (DWORD)o; }
static BOOL ReadFile(HANDLE h, void *b, DWORD n, DWORD *got, void *o) {
    (void)h; (void)o; memset(b, 0, n); memcpy(b, game_file_signature, strlen(game_file_signature)); *got = n; return TRUE;
}
static BOOL CloseHandle(HANDLE h) { (void)h; return TRUE; }
static wchar_t copied[MAX_PATH];
static BOOL CopyFileW(LPCWSTR from, LPCWSTR to, BOOL keep) {
    (void)keep; if (wcscmp(from, L"S:\\Game\\amd_fidelityfx_dx12.dll")) return FALSE; wcscpy(copied, to); return TRUE;
}
static int loads;
static HMODULE LoadLibraryW(LPCWSTR p) { loads++; return copied[0] && !wcscmp(p, copied) ? (HMODULE)3 : NULL; }
FARPROC GetProcAddress(HMODULE m, const char *name);
'''

SEAM_H = r'''
#pragma once
#include "windows.h"
#include "fsr4_seam_proto.h"
typedef void *VkDevice, *VkPhysicalDevice, *VkCommandBuffer;
typedef void *(*PFN_wlVkGetDeviceProcAddr)(VkDevice, const char *);
typedef struct { int ready; } WlSeamClient;
static int dd_env_is_on(const char *n) { (void)n; return 0; }
static float dd_render_scale(void) { return 0.0f; }
static int upscaled;
static void wl_seam_init(WlSeamClient *s, void *i, void *p, void *d, PFN_wlVkGetDeviceProcAddr g) {
    (void)i; (void)p; (void)d; (void)g; s->ready = 1;
}
static void wl_seam_destroy(WlSeamClient *s) { s->ready = 0; }
static int wl_seam_live_backend(WlSeamClient *s, int *on) { (void)s; *on = 1; return 0; }
static int wl_seam_dispatch_or_blit(WlSeamClient *s, VkCommandBuffer c, WlFsr4FrameDesc *f) {
    (void)s; (void)c; (void)f; upscaled++; return 1;
}
'''

INTEROP_H = r'''
#pragma once
typedef struct WlID3D12DXVKInteropDevice1 WlID3D12DXVKInteropDevice1;
typedef struct {
    int (*Release)(WlID3D12DXVKInteropDevice1 *);
    int (*GetVulkanHandles)(WlID3D12DXVKInteropDevice1 *, void **, void **, void **);
} InteropVtbl;
struct WlID3D12DXVKInteropDevice1 { const InteropVtbl *lpVtbl; };
static WlID3D12DXVKInteropDevice1 *wl_query_vkd3d_interop(void *d) { (void)d; return 0; }
static int wl_vkd3d_resource_info(void *i, void *r, UINT64 *a, UINT64 *b, UINT32 *c) {
    (void)i; (void)r; (void)a; (void)b; (void)c; return 1;
}
static int wl_vkd3d_begin_cb(void *i, void *l, void **c, void **u) { (void)i; (void)l; (void)c; (void)u; return 0; }
static void wl_vkd3d_end_cb(void *i, void *l, void *u) { (void)i; (void)l; (void)u; }
'''

XESS_H = r'''
#pragma once
typedef struct { int unused; } WlXess3State;
static void wl_xess3_destroy(WlXess3State *s) { (void)s; }
static void wl_xess3_tag_no_views(WlFsr4FrameDesc *f) { (void)f; }
static void wl_xess3_tag_fallback(WlXess3State *s, WlFsr4FrameDesc *f) { (void)s; (void)f; }
static void wl_xess3_on_inactive(WlXess3State *s) { (void)s; }
static int wl_xess3_eval_d3d12(WlXess3State *s, WlSeamClient *c, void *i, void *d, void *l, WlFsr4FrameDesc *f,
                               void *a, void *b, void *m, void *o, void *x) {
    (void)s; (void)c; (void)i; (void)d; (void)l; (void)f; (void)a; (void)b; (void)m; (void)o; (void)x; return 0;
}
'''

MAIN = r'''
#undef NDEBUG
#include <assert.h>
#include "wl_ffx_bridge.c"

enum { CREATE, DESTROY, CONFIGURE, QUERY, DISPATCH };
static int calls[5], game_object;
static ffxReturnCode_t game_create(ffxContext *c, ffxApiHeader *d, const ffxAllocationCallbacks *m) {
    (void)d; (void)m; calls[CREATE]++; *c = &game_object; return FFX_API_RETURN_OK;
}
static ffxReturnCode_t game_destroy(ffxContext *c, const ffxAllocationCallbacks *m) {
    (void)m; calls[DESTROY]++; *c = NULL; return FFX_API_RETURN_OK;
}
static ffxReturnCode_t game_configure(ffxContext *c, const ffxApiHeader *d) { (void)c; (void)d; calls[CONFIGURE]++; return 40; }
static ffxReturnCode_t game_query(ffxContext *c, ffxApiHeader *d) { (void)c; (void)d; calls[QUERY]++; return 41; }
static ffxReturnCode_t game_dispatch(ffxContext *c, const ffxApiHeader *d) { (void)c; (void)d; calls[DISPATCH]++; return 42; }
FARPROC GetProcAddress(HMODULE m, const char *name) {
    assert(m == (HMODULE)3);
    if (!strcmp(name, "ffxCreateContext")) return (FARPROC)game_create;
    if (!strcmp(name, "ffxDestroyContext")) return (FARPROC)game_destroy;
    if (!strcmp(name, "ffxConfigure")) return (FARPROC)game_configure;
    if (!strcmp(name, "ffxQuery")) return (FARPROC)game_query;
    if (!strcmp(name, "ffxDispatch")) return (FARPROC)game_dispatch;
    return NULL;
}

int main(int argc, char **argv) {
    ffxApiHeader swapchain = {0x00030006u, NULL}, generate = {0x00020003u, NULL}, configure = {0x00020002u, NULL};
    ffxCreateBackendVKDesc vk = {{FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK, NULL}, {&vk, &vk, NULL}};
    ffxCreateContextDescUpscale up = {{FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE, &vk.header}, 0, {960, 540}, {1920, 1080}, NULL};
    ffxDispatchDescUpscale frame = {{FFX_API_DISPATCH_DESC_TYPE_UPSCALE, NULL}};
    uint64_t count = 0;
    ffxQueryDescGetVersions upscalers = {{FFX_API_QUERY_DESC_TYPE_GET_VERSIONS, NULL}, FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE,
                                         NULL, &count, NULL, NULL};
    ffxQueryDescGetVersions generators = upscalers;
    ffxContext game = NULL, own = NULL, none = NULL;
    generators.createDescType = 0x00020001u;
    frame.commandList = &frame;

    if (argc > 1) {
        game_file_signature = argv[1];
        assert(ffxCreateContext(&game, &swapchain, NULL) == FFX_API_RETURN_NO_PROVIDER && !game);
        assert(ffxQuery(NULL, &generators.header) == FFX_API_RETURN_NO_PROVIDER);
        assert(ffxCreateContext(&own, &up.header, NULL) == FFX_API_RETURN_OK && own);
        assert(loads == 0 && locked == 0);
        return 0;
    }

    assert(ffxCreateContext(&own, &up.header, NULL) == FFX_API_RETURN_OK && own && loads == 0);
    assert(ffxCreateContext(&game, &swapchain, NULL) == FFX_API_RETURN_OK && game == &game_object);
    assert(calls[CREATE] == 1 && loads == 1 && !wcscmp(copied, L"C:\\Temp\\droiddeck_amd_fidelityfx_dx12.dll"));

    assert(ffxConfigure(&game, &configure) == 40);
    assert(ffxConfigure(&own, &configure) == FFX_API_RETURN_OK && ffxConfigure(NULL, &configure) == FFX_API_RETURN_OK);
    assert(calls[CONFIGURE] == 1);

    assert(ffxQuery(NULL, &upscalers.header) == FFX_API_RETURN_OK && count == 2);
    assert(ffxQuery(&none, &upscalers.header) == FFX_API_RETURN_OK && ffxQuery(&own, &upscalers.header) == FFX_API_RETURN_OK);
    assert(calls[QUERY] == 0);
    assert(ffxQuery(NULL, &generators.header) == 41 && ffxQuery(&game, &upscalers.header) == 41 && calls[QUERY] == 2);

    assert(ffxDispatch(&game, &generate) == 42 && upscaled == 0);
    assert(ffxDispatch(&own, &frame.header) == FFX_API_RETURN_OK && upscaled == 1 && calls[DISPATCH] == 1);

    assert(ffxDestroyContext(&own, NULL) == FFX_API_RETURN_OK && !own && calls[DESTROY] == 0);
    assert(ffxDestroyContext(&game, NULL) == FFX_API_RETURN_OK && !game && calls[DESTROY] == 1);
    assert(loads == 1 && locked == 0);
    return 0;
}
'''


class UpscaleFfxOriginalTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        compiler = os.environ.get('CC') or shutil.which('cc') or shutil.which('gcc') or shutil.which('clang')
        if not compiler:
            raise unittest.SkipTest('no C compiler')
        cls.work = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.work.cleanup)
        work = Path(cls.work.name)
        for name, text in {'windows.h': WINDOWS_H, 'wl_seam_client.h': SEAM_H, 'wl_vkd3d_interop.h': INTEROP_H,
                           'wl_xess3_direct.h': XESS_H, 'main.c': MAIN}.items():
            (work / name).write_text(text)
        for name in ('wl_ffx_bridge.c', 'fsr4_seam_proto.h'):
            shutil.copy(BRIDGES / name, work / name)
        cls.program = work / 'bridge'
        subprocess.run([compiler, '-std=gnu11', '-w', '-I', str(work), str(work / 'main.c'), '-o', str(cls.program), '-lm'],
                       check=True)

    def run_bridge(self, *args):
        result = subprocess.run([str(self.program), *args], capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_frame_generation_goes_to_the_games_dll(self):
        self.run_bridge()

    def test_wine_files_are_not_taken_for_the_games_dll(self):
        for signature in ('Wine builtin DLL', 'Wine placeholder DLL'):
            with self.subTest(signature):
                self.run_bridge(signature)


if __name__ == '__main__':
    unittest.main()
