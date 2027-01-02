import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

TESTS = Path(__file__).resolve().parent
sys.path.insert(0, str(TESTS))
from test_vk_external_image_sync import vulkan_include_args
from test_vk_pending_completion import function

CPP = TESTS.parents[1] / "app/src/main/cpp"
SRC = CPP / "waylandcomp/src"

RUNNER = r'''
#include <assert.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/wait.h>
#include <unistd.h>
#include "dmabuf_trial.h"

int main(int argc, char **argv) {
    assert(argc == 3);
    int fd = open("/dev/null", O_RDONLY | O_CLOEXEC);
    assert(fd >= 0);
    assert(dup2(fd, 20) == 20);
    sigset_t blocked;
    sigemptyset(&blocked);
    sigaddset(&blocked, SIGSEGV);
    sigaddset(&blocked, SIGTERM);
    assert(sigprocmask(SIG_BLOCK, &blocked, NULL) == 0);
    const enum dd_dmabuf_trial_result r = dd_dmabuf_trial_run(argv[1], fd, 8192, atoi(argv[2]), 700);
    assert(waitpid(-1, NULL, WNOHANG) == -1 && errno == ECHILD);
    assert(fcntl(fd, F_GETFD) == FD_CLOEXEC);
    assert(dd_dmabuf_trial_run(argv[1], -1, 8192, 0, 700) == DD_DMABUF_TRIAL_NOT_RUN);
    assert(dd_dmabuf_trial_run(argv[1], fd, 0, 0, 700) == DD_DMABUF_TRIAL_NOT_RUN);
    assert(dd_dmabuf_trial_run(NULL, fd, 8192, 0, 700) == DD_DMABUF_TRIAL_NOT_RUN);
    puts(dd_dmabuf_trial_name(r));
    return 0;
}
'''

HELPER = r'''
#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
int main(int argc, char **argv) {
    if (argc != 3 || strcmp(argv[1], "8192") || strcmp(argv[2], DIRECTION) || fcntl(3, F_GETFD) != 0) return 9;
    BEHAVIOUR
}
'''

SHIPPED = r'''
#include <assert.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include "dmabuf_trial.h"
enum { IMPORTED = 0, REFUSED = 1, UNUSABLE = 2 };
static int trial(uint64_t size, int written) {
    if (size != 8192 || written || fcntl(DD_DMABUF_TRIAL_FD, F_GETFD) < 0 || fcntl(20, F_GETFD) != -1) return UNUSABLE;
    usleep(150000);
    %(behaviour)s
}
%(main)s
'''

POLICY = r'''
#define _GNU_SOURCE
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <vulkan/vulkan.h>
#include "dmabuf_trial.h"
#include "vk_linear_dmabuf.h"

static int g_dmabuf_import;
static int g_dmabuf_trials[2] = {-1, -1};
static char *g_native_lib_dir = "/libs";
static int g_custom_driver_loaded;
static int runs, last_written;
static uint64_t last_size;
static char last_binary[512];
static enum dd_dmabuf_trial_result next;
static int64_t perf_now(void) { return 0; }
static void droiddeck_log(const char *tag, const char *fmt, ...) { (void)tag; (void)fmt; }
enum dd_dmabuf_trial_result dd_dmabuf_trial_run(const char *binary, int fd, uint64_t size, int written, int limit_ms) {
    (void)fd;
    assert(limit_ms == DD_DMABUF_TRIAL_LIMIT_MS);
    runs++;
    last_written = written;
    last_size = size;
    snprintf(last_binary, sizeof(last_binary), "%%s", binary);
    return next;
}
const char *dd_dmabuf_trial_name(enum dd_dmabuf_trial_result r) { (void)r; return ""; }

%(usable)s
%(note)s

static void forget(void) { g_dmabuf_trials[0] = g_dmabuf_trials[1] = -1; runs = 0; }

int main(void) {
    int fd = memfd_create("frame", 0);
    assert(fd >= 0 && ftruncate(fd, 12288) == 0);

    g_dmabuf_import = 1;
    next = DD_DMABUF_TRIAL_CRASHED;
    assert(dmabuf_import_usable(fd, 0) == 1 && dmabuf_import_usable(fd, 1) == 1 && runs == 0);
    note_refused_dmabuf(0, VK_ERROR_INVALID_EXTERNAL_HANDLE);
    assert(dmabuf_import_usable(fd, 0) == 1);

    g_dmabuf_import = 0;
    forget();
    next = DD_DMABUF_TRIAL_IMPORTED;
    assert(dmabuf_import_usable(fd, 0) == 1 && runs == 1 && last_written == 0 && last_size == 12288);
    assert(!strcmp(last_binary, "/libs/libdddmabuftrial.so"));
    assert(lseek(fd, 0, SEEK_CUR) == 0);
    assert(dmabuf_import_usable(fd, 0) == 1 && runs == 1);
    next = DD_DMABUF_TRIAL_REFUSED;
    assert(dmabuf_import_usable(fd, 1) == 0 && runs == 2 && last_written == 1);
    assert(dmabuf_import_usable(fd, 1) == 0 && dmabuf_import_usable(fd, 0) == 1 && runs == 2);
    note_refused_dmabuf(0, VK_ERROR_OUT_OF_DEVICE_MEMORY);
    assert(dmabuf_import_usable(fd, 0) == 1 && runs == 2);
    note_refused_dmabuf(0, VK_ERROR_INVALID_EXTERNAL_HANDLE);
    assert(dmabuf_import_usable(fd, 0) == 0 && runs == 2);

    for (next = DD_DMABUF_TRIAL_REFUSED; next <= DD_DMABUF_TRIAL_NOT_RUN; next++) {
        forget();
        assert(dmabuf_import_usable(fd, 0) == 0 && runs == 1);
    }

    forget();
    g_custom_driver_loaded = 1;
    assert(dmabuf_import_usable(fd, 0) == 1 && dmabuf_import_usable(fd, 1) == 1 && runs == 0);
    note_refused_dmabuf(1, VK_ERROR_INVALID_EXTERNAL_HANDLE);
    assert(dmabuf_import_usable(fd, 1) == 0 && dmabuf_import_usable(fd, 0) == 1 && runs == 0);
    return 0;
}
'''

IDENTITY = r'''
#include <assert.h>
#include <stdio.h>
#include <vulkan/vulkan.h>

static struct { PFN_vkGetPhysicalDeviceProperties2 GetPhysicalDeviceProperties2; } g_vk;
static VkPhysicalDevice g_pd;
static char g_display_driver[512];
static const char *g_gpu_name = "gpu", *g_library_name = "custom.so";
static int g_custom_driver_loaded, custom = 1;
static VkDriverId id;
static int vk_loader_custom(void) { return custom; }
static void droiddeck_log(const char *tag, const char *fmt, ...) { (void)tag; (void)fmt; }
static void props(VkPhysicalDevice pd, VkPhysicalDeviceProperties2 *p) {
    (void)pd;
    ((VkPhysicalDeviceDriverProperties *)p->pNext)->driverID = id;
}

%(proprietary)s
%(log)s

static int loaded(VkDriverId running) {
    id = running;
    log_display_driver();
    return g_custom_driver_loaded;
}

int main(void) {
    g_vk.GetPhysicalDeviceProperties2 = props;
    assert(loaded(VK_DRIVER_ID_MESA_TURNIP));
    assert(!loaded(VK_DRIVER_ID_QUALCOMM_PROPRIETARY));
    assert(loaded(VK_DRIVER_ID_MESA_PANVK));
    assert(!loaded(VK_DRIVER_ID_ARM_PROPRIETARY));
    assert(!loaded((VkDriverId)0));
    custom = 0;
    assert(!loaded(VK_DRIVER_ID_MESA_TURNIP));
    custom = 1;
    assert(loaded(VK_DRIVER_ID_MESA_TURNIP));
    g_vk.GetPhysicalDeviceProperties2 = NULL;
    log_display_driver();
    assert(!g_custom_driver_loaded);
    return 0;
}
'''

LOADER = r'''
#define _GNU_SOURCE
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <vulkan/vulkan.h>

#define TAG ""
#define RTLD_LOCAL 0
#define RTLD_NOW 2
#define ADRENOTOOLS_DRIVER_CUSTOM 1
#define ANDROID_LOG_INFO 4
#define ANDROID_LOG_WARN 5
#define ANDROID_LOG_ERROR 6
#define __android_log_print(...) ((void)0)
#define VK_GLOBAL_FUNCS(X) X(CreateInstance)
static struct { PFN_vkCreateInstance CreateInstance; } g_vk;
static void *g_handle;
static int g_custom;
static PFN_vkGetInstanceProcAddr g_gip;
static int loads, system_opened, object;
static VkResult create(const VkInstanceCreateInfo *i, const VkAllocationCallbacks *a, VkInstance *o) {
    (void)i; (void)a; (void)o;
    return VK_SUCCESS;
}
static PFN_vkVoidFunction proc(VkInstance i, const char *name) { (void)i; (void)name; return (PFN_vkVoidFunction)create; }
static void *adrenotools_open_libvulkan(int mode, int flags, const char *tmp, const char *hooks, const char *dir,
                                        const char *name, const char *redirect, void **mapping) {
    (void)mode; (void)flags; (void)tmp; (void)hooks; (void)dir; (void)name; (void)redirect; (void)mapping;
    return loads ? &object : NULL;
}
static void *dlopen(const char *name, int mode) { (void)name; (void)mode; system_opened++; return &object; }
static void *dlsym(void *handle, const char *name) { (void)handle; (void)name; return (void *)proc; }
static int dlclose(void *handle) { (void)handle; return 0; }

%(functions)s

int main(int argc, char **argv) {
    assert(argc == 2);
    assert(vk_loader_open(argv[1], "custom.so", "/libs") == 0 && system_opened == 1 && !vk_loader_custom());
    vk_loader_close();
    loads = 1;
    assert(vk_loader_open(argv[1], "custom.so", "/libs") == 0 && system_opened == 1 && vk_loader_custom());
    vk_loader_close();
    assert(!vk_loader_custom());
    assert(vk_loader_open(NULL, NULL, NULL) == 0 && system_opened == 2 && !vk_loader_custom());
    return 0;
}
'''


class DmabufTrialTest(unittest.TestCase):
    def setUp(self):
        self.cc = shutil.which(os.environ.get("CC", "cc"))
        if not self.cc:
            self.fail("A C compiler is required for the dma-buf trial tests")
        temp = tempfile.TemporaryDirectory(prefix="droiddeck-dmabuf-trial-")
        self.addCleanup(temp.cleanup)
        self.tmp = Path(temp.name)

    def build(self, name, text, *extra):
        source = self.tmp / f"{name}.c"
        source.write_text(text)
        out = self.tmp / name
        built = subprocess.run([self.cc, "-std=gnu11", "-Wall", "-Wextra", "-Werror", "-UNDEBUG", "-I", str(SRC), *vulkan_include_args(),
                                str(source), *map(str, extra), "-o", str(out)], capture_output=True, text=True)
        self.assertEqual(built.returncode, 0, built.stdout + built.stderr)
        return out

    def test_each_way_the_trial_can_end(self):
        runner = self.build("runner", RUNNER, SRC / "dmabuf_trial.c")
        cases = {
            "imported": "return 0;",
            "refused": "return 1;",
            "could not run": "return 2;",
            "crashed": "raise(SIGSEGV); return 0;",
            "timed out": "for (;;) pause();",
            "imported ": "if (fork() == 0) { sleep(2); _exit(0); } return 0;",
        }
        for i, (expected, behaviour) in enumerate(cases.items()):
            for written, direction in ((0, "read"), (1, "write")):
                with self.subTest(expected=expected, direction=direction):
                    helper = self.build(f"helper{i}{written}", HELPER.replace("DIRECTION", f'"{direction}"')
                                        .replace("BEHAVIOUR", behaviour))
                    ran = subprocess.run([str(runner), str(helper), str(written)], capture_output=True, text=True, timeout=30)
                    self.assertEqual(ran.returncode, 0, ran.stderr)
                    self.assertEqual(ran.stdout.strip(), expected.strip())
        ran = subprocess.run([str(runner), str(self.tmp / "missing"), "0"], capture_output=True, text=True, timeout=30)
        self.assertEqual((ran.returncode, ran.stdout.strip()), (0, "could not run"), ran.stderr)

    def test_the_shipped_helper_is_heard_until_it_ends(self):
        runner = self.build("runner", RUNNER, SRC / "dmabuf_trial.c")
        text = (CPP / "dmabuftrial/dddmabuftrial.c").read_text()
        for expected, behaviour in {"imported": "return IMPORTED;", "refused": "return REFUSED;", "crashed": "abort();",
                                    "timed out": "for (;;) pause();"}.items():
            with self.subTest(expected=expected):
                helper = self.build("shipped", SHIPPED % {"behaviour": behaviour, "main": function(text, "main")})
                ran = subprocess.run([str(runner), str(helper), "0"], capture_output=True, text=True, timeout=30)
                self.assertEqual((ran.returncode, ran.stdout.strip()), (0, expected), ran.stderr)

    def test_the_end_is_waited_for_without_polling_the_process(self):
        body = function((SRC / "dmabuf_trial.c").read_text(), "dd_dmabuf_trial_run")
        self.assertNotRegex(body, r"\b(for|while|nanosleep|usleep)\b")
        self.assertIn("trial_wait(alive[0], limit_ms)", body)

    def test_who_is_tried_and_what_is_remembered(self):
        vk = (SRC / "vk_present.c").read_text()
        policy = self.build("policy", POLICY % {"usable": function(vk, "dmabuf_import_usable"),
                                                "note": function(vk, "note_refused_dmabuf")})
        ran = subprocess.run([str(policy)], capture_output=True, text=True, timeout=30)
        self.assertEqual(ran.returncode, 0, ran.stderr)

    def test_no_import_is_reached_before_the_trial(self):
        body = function((SRC / "vk_present.c").read_text(), "vkp_image_import_dmabuf")
        trial = body.index("int importable = dmabuf_import_usable(fd, as_blit_dst);")
        self.assertLess(trial, body.index("import_linear_dmabuf("))
        self.assertLess(trial, body.index("AllocateMemory("))
        self.assertIn("if (!importable && (as_blit_dst || modifier != 0)) return NULL;", body)
        self.assertLess(body.index("if (padded_target || !importable || implicit_linear) { free(img); return NULL; }"), body.index("AllocateMemory("))

    def test_a_custom_driver_that_did_not_load_is_not_trusted(self):
        text = (SRC / "vk_loader.c").read_text()
        loader = self.build("loader", LOADER % {"functions": "\n".join(function(text, name) for name in (
            "vk_loader_open", "vk_loader_custom", "vk_loader_close"))})
        ran = subprocess.run([str(loader), str(self.tmp / "driver")], capture_output=True, text=True, timeout=30)
        self.assertEqual(ran.returncode, 0, ran.stderr)

    def test_a_custom_driver_is_trusted_only_when_it_is_the_one_running(self):
        vk = (SRC / "vk_present.c").read_text()
        identity = self.build("identity", IDENTITY % {"proprietary": function(vk, "is_proprietary"),
                                                      "log": function(vk, "log_display_driver")})
        ran = subprocess.run([str(identity)], capture_output=True, text=True, timeout=30)
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertLess(vk.index("    log_display_driver();"), vk.index("static int dmabuf_import_usable("))

    def test_a_driver_change_forgets_the_trial(self):
        vk = (SRC / "vk_present.c").read_text()
        reset = "g_dmabuf_trials[0] = g_dmabuf_trials[1] = -1;"
        self.assertIn(reset, function(vk, "vk_present_set_driver"))
        self.assertRegex(vk, r"g_library_name = NULL;\s*" + re.escape(reset))

    def test_the_helper_is_packaged_under_the_name_the_compositor_runs(self):
        cmake = (CPP / "CMakeLists.txt").read_text()
        name = re.search(r'#define DD_DMABUF_TRIAL_BINARY "lib(\w+)\.so"', (SRC / "dmabuf_trial.h").read_text()).group(1)
        self.assertIn(f"add_executable({name} ", cmake)
        self.assertIn(f'OUTPUT_NAME "{name}"', cmake)
        self.assertIn("src/dmabuf_trial.c", (CPP / "waylandcomp/CMakeLists.txt").read_text())


if __name__ == "__main__":
    unittest.main()
