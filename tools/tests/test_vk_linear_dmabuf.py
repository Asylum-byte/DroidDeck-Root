import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from tools.tests.test_vk_external_image_sync import vulkan_include_args
from tools.tests.test_vk_pending_completion import function

TESTS = Path(__file__).resolve().parent
SRC = TESTS.parents[1] / "app/src/main/cpp/waylandcomp/src"

LAYER_HARNESS = r'''
#include <assert.h>
#include <stdint.h>
#include <string.h>
#include <stdarg.h>
#include <vulkan/vulkan.h>
#include "vk_external_image_sync.h"
#include "vk_linear_dmabuf.h"

typedef struct AHardwareBuffer AHardwareBuffer;
enum vkp_image_source {
    VKP_IMAGE_SOURCE_NONE = 0,
    VKP_IMAGE_SOURCE_DMABUF,
    VKP_IMAGE_SOURCE_AHB_WLEGL,
    VKP_IMAGE_SOURCE_AHB_SOURCE,
    VKP_IMAGE_SOURCE_AHB_TARGET,
    VKP_IMAGE_SOURCE_SHM
};
%(image)s
struct vkp_draw {
    struct vkp_image *img;
    float sx, sy, sw, sh;
    int dx, dy, dw, dh;
    int blend;
};
struct draw_list { struct vkp_draw *d; int n, cap; };
static const uint32_t g_qfam = 2;
%(foreign)s
%(is_dmabuf)s
%(width)s
%(height)s
static int black_fill_below(const struct draw_list *dl, int n) { (void)dl; (void)n; return 0; }
#define LAYER_CANDIDATE_DIAGNOSTICS 32u
static unsigned g_layer_candidate_diag_count;
static int g_layer_candidate_diag_limit;
static void droiddeck_log(const char *tag, const char *fmt, ...) { (void)tag; (void)fmt; }
%(candidate_skip)s
%(candidate)s

static int candidate(struct vkp_image *img) {
    struct vkp_draw d = {.img = img, .sw = 1560, .sh = 720, .dw = 1560, .dh = 720};
    struct draw_list dl = {.d = &d, .n = 1, .cap = 1};
    return layer_candidate(&dl, 1560, 720);
}

static int foreign_pair(struct vkp_image *img) {
    struct vkp_external_client_barrier_pair pair;
    return vkp_external_client_barrier_pair(img->image, g_qfam, foreign_image(img), img->blit_dst, &pair);
}

int main(void) {
    struct vkp_image staged = {.w = 1560, .h = 720, .dmabuf = 1, .staged = 1};
    assert(candidate(&staged) == 0);
    assert(!foreign_pair(&staged));

    struct vkp_image client = {.w = 1560, .h = 720, .dmabuf = 1};
    assert(candidate(&client) == 0);
    assert(foreign_pair(&client));

    struct vkp_image shm = {.w = 1560, .h = 720};
    assert(candidate(&shm) == -1);
    assert(!foreign_pair(&shm));

    struct vkp_image layer = {.w = 1560, .h = 720, .dmabuf = 1, .blit_dst = 1};
    assert(candidate(&layer) == -1);
    assert(!foreign_pair(&layer));
    return 0;
}
'''

MAPPED_HARNESS = r'''
#define _GNU_SOURCE
#include <assert.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <linux/dma-buf.h>
#include <vulkan/vulkan.h>
#include "vk_linear_dmabuf.h"

typedef struct AHardwareBuffer AHardwareBuffer;
%(image)s

static int sync_errors[4], sync_calls, sync_starts, sync_ends, sync_real;
static int stub_ioctl(int fd, unsigned long request, struct dma_buf_sync *sync) {
    if (sync_real) return ioctl(fd, request, sync);
    assert(request == DMA_BUF_IOCTL_SYNC);
    const int error = sync_calls < 4 ? sync_errors[sync_calls] : 0;
    sync_calls++;
    if (error) { errno = error; return -1; }
    if (sync->flags & DMA_BUF_SYNC_END) sync_ends++;
    else sync_starts++;
    return 0;
}
#define ioctl stub_ioctl

static void droiddeck_log(const char *tag, const char *fmt, ...) { (void)tag; (void)fmt; }
#define LOGE(...) droiddeck_log("error", __VA_ARGS__)

static const VkDevice g_dev = (VkDevice)(uintptr_t)0x10;
static const uint32_t g_qfam = 2;
static VkPhysicalDeviceMemoryProperties g_memprops;
static uint8_t staging[4096], picture[4096];
static uint32_t allocated_type = 99;
static int barriers, copies, freed_buffers, freed_memory;
static VkBufferMemoryBarrier first_buffer_barrier;
static uint32_t buffer_barrier_counts[4];

static void stub_barrier(VkCommandBuffer cmd, VkPipelineStageFlags src, VkPipelineStageFlags dst, VkDependencyFlags dep,
                         uint32_t nm, const VkMemoryBarrier *m, uint32_t nb, const VkBufferMemoryBarrier *b,
                         uint32_t ni, const VkImageMemoryBarrier *i) {
    (void)cmd; (void)src; (void)dst; (void)dep; (void)nm; (void)m; (void)ni; (void)i;
    if (barriers == 0 && nb) first_buffer_barrier = b[0];
    if (barriers < 4) buffer_barrier_counts[barriers] = nb;
    barriers++;
}
static void stub_copy(VkCommandBuffer cmd, VkBuffer b, VkImage i, VkImageLayout l, uint32_t n, const VkBufferImageCopy *r) {
    (void)cmd; (void)b; (void)i; (void)l; (void)n; (void)r;
    memcpy(picture, staging, sizeof(picture));
    copies++;
}
static VkResult stub_create_buffer(VkDevice d, const VkBufferCreateInfo *ci, const VkAllocationCallbacks *a, VkBuffer *out) {
    (void)d; (void)a;
    assert(ci->pNext == NULL);
    assert(ci->usage == VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
    *out = (VkBuffer)(uintptr_t)0x20;
    return VK_SUCCESS;
}
static void stub_buffer_reqs(VkDevice d, VkBuffer b, VkMemoryRequirements *r) {
    (void)d; (void)b;
    r->size = sizeof(staging); r->alignment = 64; r->memoryTypeBits = 0x3;
}
static VkResult stub_allocate(VkDevice d, const VkMemoryAllocateInfo *info, const VkAllocationCallbacks *a, VkDeviceMemory *out) {
    (void)d; (void)a;
    assert(info->pNext == NULL);
    allocated_type = info->memoryTypeIndex;
    *out = (VkDeviceMemory)(uintptr_t)0x30;
    return VK_SUCCESS;
}
static VkResult stub_bind(VkDevice d, VkBuffer b, VkDeviceMemory m, VkDeviceSize o) { (void)d; (void)b; (void)m; (void)o; return VK_SUCCESS; }
static VkResult stub_map(VkDevice d, VkDeviceMemory m, VkDeviceSize o, VkDeviceSize s, VkMemoryMapFlags f, void **out) {
    (void)d; (void)m; (void)o; (void)s; (void)f;
    *out = staging;
    return VK_SUCCESS;
}
static void stub_destroy_image(VkDevice d, VkImage i, const VkAllocationCallbacks *a) { (void)d; (void)i; (void)a; }
static void stub_destroy_image_view(VkDevice d, VkImageView v, const VkAllocationCallbacks *a) { (void)d; (void)v; (void)a; }
static void stub_destroy_buffer(VkDevice d, VkBuffer b, const VkAllocationCallbacks *a) { (void)d; (void)b; (void)a; freed_buffers++; }
static void stub_free(VkDevice d, VkDeviceMemory m, const VkAllocationCallbacks *a) { (void)d; (void)m; (void)a; freed_memory++; }

#define FLIGHTS 6
static struct { VkFence in_done, out_done; } g_flight[FLIGHTS];
static int fence_done[FLIGHTS];
static uint64_t g_flights_in, g_flights_out;
#define OUT_MARK (1ull << 63)
static int g_unsettled;
static const int g_dev_state = 1;
static int waits;
static VkFence waited;
static uint8_t staged_before_wait[4096];

static int fence_slot(VkFence f) {
    for (int i = 0; i < FLIGHTS; i++) if (g_flight[i].in_done == f) return i;
    assert(0);
    return -1;
}
static VkResult stub_wait_fences(VkDevice d, uint32_t n, const VkFence *f, VkBool32 all, uint64_t t) {
    (void)d; (void)all;
    assert(n == 1 && t == 0);
    return fence_done[fence_slot(*f)] ? VK_SUCCESS : VK_TIMEOUT;
}
static VkResult timed_wait(VkFence fence, uint64_t timeout) {
    assert(timeout > 0);
    waits++;
    waited = fence;
    memcpy(staged_before_wait, staging, sizeof(staging));
    fence_done[fence_slot(fence)] = 1;
    return VK_SUCCESS;
}
static void queue_frame(void) {
    fence_done[g_flights_in %% FLIGHTS] = 0;
    g_flights_in++;
    g_unsettled = 1;
}

static struct {
    PFN_vkCmdPipelineBarrier CmdPipelineBarrier;
    PFN_vkCmdCopyBufferToImage CmdCopyBufferToImage;
    PFN_vkCreateBuffer CreateBuffer;
    PFN_vkGetBufferMemoryRequirements GetBufferMemoryRequirements;
    PFN_vkAllocateMemory AllocateMemory;
    PFN_vkBindBufferMemory BindBufferMemory;
    PFN_vkMapMemory MapMemory;
    PFN_vkUnmapMemory UnmapMemory;
    PFN_vkDestroyImage DestroyImage;
    PFN_vkDestroyImageView DestroyImageView;
    PFN_vkDestroyBuffer DestroyBuffer;
    PFN_vkFreeMemory FreeMemory;
    PFN_vkWaitForFences WaitForFences;
} g_vk = {stub_barrier, stub_copy, stub_create_buffer, stub_buffer_reqs, stub_allocate, stub_bind, stub_map, NULL,
          stub_destroy_image, stub_destroy_image_view, stub_destroy_buffer, stub_free, stub_wait_fences};

%(passed)s
%(note)s
%(memory_type)s
%(copy)s
%(stage)s
%(destroy)s
%(map)s

static int show(struct vkp_image *img) {
    if (refresh_linear_dmabuf(img) != 0) return -1;
    stage_linear_buffer((VkCommandBuffer)(uintptr_t)0x50, img);
    return 0;
}

static void fill(int fd, uint8_t seed, size_t n) {
    uint8_t buf[4096];
    for (size_t i = 0; i < n; i++) buf[i] = (uint8_t)(seed + i * 7);
    assert(pwrite(fd, buf, n, 0) == (ssize_t)n);
}

int main(void) {
    g_memprops.memoryTypeCount = 2;
    g_memprops.memoryTypes[0].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    g_memprops.memoryTypes[1].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;

    VkBufferImageCopy copy;
    const VkDeviceSize need = vkp_linear_dmabuf_copy(VK_FORMAT_B8G8R8A8_UNORM, 12, 8, 64, 0, &copy);
    assert(need == 64 * 7 + 12 * 4);
    const size_t size = 1024;
    int fd = memfd_create("linear-frame", 0);
    assert(fd >= 0);
    assert(ftruncate(fd, (off_t)size) == 0);
    fill(fd, 1, size);

    struct vkp_image img = {.w = 12, .h = 8, .dmabuf = 1, .image = (VkImage)(uintptr_t)0x40};
    int take = fd;
    memset(staging, 0xaa, sizeof(staging));
    assert(map_dmabuf_buffer(&img, &take, size, need) == VK_SUCCESS);
    assert(take == -1);
    assert(img.cpu_fd == fd);
    assert(img.cpu_size == need);
    assert(img.cpu_dst == staging);
    assert(allocated_type == 1);
    img.linear_copy = copy;
    img.staged = 1;
    assert(sync_starts == 1 && sync_ends == 1);
    for (size_t i = 0; i < sizeof(staging); i++) assert(staging[i] == 0xaa);

    for (int failing = 0; failing < 2; failing++) {
        sync_calls = 0;
        sync_errors[failing] = EIO;
        assert(show(&img) == -1);
        assert(copies == 0 && barriers == 0 && img.cpu_fresh);
        assert(vkp_take_copy_retry() == 16 && vkp_take_copy_retry() == 0);
        sync_errors[failing] = 0;
    }

    fill(fd, 9, size);
    uint8_t want[4096];
    assert(pread(fd, want, (size_t)need, 0) == (ssize_t)need);
    assert(show(&img) == 0);
    assert(memcmp(staging, want, (size_t)need) == 0);
    assert(copies == 1 && barriers == 2);
    assert(first_buffer_barrier.srcQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED);
    assert(first_buffer_barrier.dstQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED);
    assert(buffer_barrier_counts[0] == 1 && buffer_barrier_counts[1] == 0);
    assert(waits == 0);

    for (int i = 0; i < FLIGHTS; i++) g_flight[i].in_done = (VkFence)(uintptr_t)(0x60 + i);
    queue_frame();
    fill(fd, 17, size);
    assert(show(&img) == 0);
    assert(copies == 2 && waits == 0);
    assert(memcmp(staging, want, (size_t)need) == 0);
    queue_frame();

    vkp_image_note_commit(&img);
    uint8_t next[4096];
    assert(pread(fd, next, (size_t)need, 0) == (ssize_t)need);
    assert(show(&img) == 0);
    assert(waits == 1 && waited == g_flight[1].in_done);
    assert(memcmp(staged_before_wait, want, (size_t)need) == 0);
    assert(memcmp(staging, next, (size_t)need) == 0);
    assert(copies == 3);

    queue_frame();
    fence_done[2] = 1;
    fill(fd, 33, size);
    assert(pread(fd, next, (size_t)need, 0) == (ssize_t)need);
    vkp_image_note_commit(&img);
    assert(show(&img) == 0);
    assert(waits == 1);
    assert(memcmp(staging, next, (size_t)need) == 0);

    for (int i = 0; i <= FLIGHTS; i++) queue_frame();
    fill(fd, 45, size);
    assert(pread(fd, next, (size_t)need, 0) == (ssize_t)need);
    vkp_image_note_commit(&img);
    assert(show(&img) == 0);
    assert(waits == 1);
    assert(memcmp(staging, next, (size_t)need) == 0);

    memcpy(want, next, (size_t)need);
    fill(fd, 61, size);
    assert(pread(fd, next, (size_t)need, 0) == (ssize_t)need);
    vkp_image_note_commit(&img);
    for (int i = 0; i < FLIGHTS; i++) fence_done[i] = 1;
    sync_calls = sync_starts = sync_ends = 0;
    sync_errors[0] = EIO;
    assert(show(&img) == 0);
    assert(sync_calls == 1 && sync_ends == 0);
    assert(memcmp(staging, want, (size_t)need) == 0);
    assert(memcmp(picture, want, (size_t)need) == 0);
    assert(vkp_take_copy_retry() == 16 && vkp_image_unread(&img));
    vkp_image_note_commit(&img);
    assert(!vkp_image_unread(&img));
    sync_calls = 0;
    assert(show(&img) == 0 && vkp_image_unread(&img));
    assert(vkp_take_copy_retry() == 32);
    sync_calls = 0;
    sync_errors[0] = EINTR; sync_errors[1] = EAGAIN;
    assert(show(&img) == 0);
    assert(sync_calls == 4 && sync_starts == 1 && sync_ends == 1);
    assert(memcmp(staging, next, (size_t)need) == 0 && !vkp_image_unread(&img));
    assert(vkp_take_copy_retry() == 0);

    fill(fd, 77, size);
    assert(pread(fd, next, (size_t)need, 0) == (ssize_t)need);
    vkp_image_note_commit(&img);
    sync_calls = 0;
    sync_errors[0] = 0; sync_errors[1] = EIO;
    memcpy(want, picture, (size_t)need);
    const int copied = copies;
    assert(show(&img) == -1);
    assert(sync_calls == 2 && img.cpu_fresh && vkp_image_unread(&img));
    assert(copies == copied && memcmp(picture, want, (size_t)need) == 0);
    assert(vkp_take_copy_retry() == 16);
    for (int wait = 32; wait <= 8192; wait *= 2) {
        sync_calls = 0;
        assert(show(&img) == -1);
        assert(vkp_take_copy_retry() == (wait < 1024 ? wait : 1024));
    }
    sync_calls = 0;
    sync_errors[1] = 0;
    assert(show(&img) == 0);
    assert(sync_calls == 2 && !img.cpu_fresh && !vkp_image_unread(&img));
    assert(memcmp(staging, next, (size_t)need) == 0);
    assert(memcmp(picture, next, (size_t)need) == 0);
    assert(vkp_take_copy_retry() == 0);

    vkp_image_note_commit(&img);
    sync_calls = 0;
    sync_errors[0] = sync_errors[1] = sync_errors[2] = EIO;
    assert(read_linear_dmabuf_now(&img) == -1 && sync_calls == 3);
    sync_calls = 0;
    sync_errors[0] = sync_errors[2] = 0;
    assert(read_linear_dmabuf_now(&img) == 0 && sync_calls == 4 && !img.cpu_fresh);
    sync_errors[1] = 0;
    assert(read_linear_dmabuf_now(&img) == 0 && sync_calls == 4);
    vkp_take_copy_retry();

    assert(show(&img) == 0);
    queue_frame();
    assert(show(&img) == 0);
    assert(img.cpu_mark == g_flights_in + 1);
    memcpy(want, next, (size_t)need);
    fill(fd, 91, size);
    assert(pread(fd, next, (size_t)need, 0) == (ssize_t)need);
    vkp_image_note_commit(&img);
    waits = 0;
    assert(show(&img) == 0);
    assert(waits == 1 && waited == g_flight[(g_flights_in - 1) %% FLIGHTS].in_done);
    assert(memcmp(staged_before_wait, want, (size_t)need) == 0);
    assert(memcmp(staging, next, (size_t)need) == 0);

    destroy_image_objects(&img);
    assert(img.cpu_src == NULL && img.cpu_dst == NULL);
    assert(freed_buffers == 1 && freed_memory == 1);
    assert(fcntl(fd, F_GETFD) == -1 && errno == EBADF);

    struct vkp_image imported = {.w = 12, .h = 8, .dmabuf = 1, .staged = 1, .image = (VkImage)(uintptr_t)0x41,
                                 .linear_buf = (VkBuffer)(uintptr_t)0x21, .linear_copy = copy};
    barriers = copies = 0;
    memset(staging, 0, sizeof(staging));
    stage_linear_buffer((VkCommandBuffer)(uintptr_t)0x50, &imported);
    assert(copies == 1 && barriers == 2);
    assert(first_buffer_barrier.srcQueueFamilyIndex == VK_QUEUE_FAMILY_FOREIGN_EXT);
    assert(first_buffer_barrier.dstQueueFamilyIndex == g_qfam);
    assert(buffer_barrier_counts[0] == 1 && buffer_barrier_counts[1] == 1);
    for (size_t i = 0; i < sizeof(staging); i++) assert(staging[i] == 0);

    vkp_take_copy_retry();
    const int retryable[] = {EIO, ENOMEM, EBUSY};
    for (int failing = 0; failing < 2; failing++)
        for (size_t e = 0; e < sizeof(retryable) / sizeof(*retryable); e++) {
            struct vkp_image late = {.w = 12, .h = 8, .dmabuf = 1, .image = (VkImage)(uintptr_t)0x42};
            int own = memfd_create("late-frame", 0);
            assert(own >= 0 && ftruncate(own, (off_t)size) == 0);
            fill(own, (uint8_t)(101 + e), size);
            assert(pread(own, next, (size_t)need, 0) == (ssize_t)need);
            sync_calls = 0;
            sync_errors[0] = sync_errors[1] = 0;
            sync_errors[failing] = retryable[e];
            assert(map_dmabuf_buffer(&late, &own, size, need) == VK_SUCCESS && own == -1);
            assert(sync_calls == failing + 1 && late.cpu_fresh && !late.cpu_ready);
            late.linear_copy = copy;
            late.staged = 1;
            sync_calls = 0;
            assert(show(&late) == -1 && vkp_take_copy_retry() == 16);
            sync_errors[failing] = 0;
            assert(show(&late) == 0 && !vkp_image_unread(&late));
            assert(memcmp(staging, next, (size_t)need) == 0);
            assert(vkp_take_copy_retry() == 0);
            destroy_image_objects(&late);
        }

    struct vkp_image unmappable = {.w = 12, .h = 8, .dmabuf = 1};
    int bad = open("/dev/null", O_WRONLY);
    assert(bad >= 0);
    int keep = bad;
    assert(map_dmabuf_buffer(&unmappable, &keep, size, need) == VK_ERROR_MEMORY_MAP_FAILED);
    assert(keep == bad);
    assert(unmappable.cpu_src == NULL && unmappable.linear_buf == VK_NULL_HANDLE);
    close(bad);

    sync_real = 1;
    for (int length = 0; length <= (int)size; length += (int)size) {
        int plain = memfd_create("not-a-dma-buf", 0);
        assert(plain >= 0 && ftruncate(plain, length) == 0);
        keep = plain;
        assert(map_dmabuf_buffer(&unmappable, &keep, size, need) == VK_ERROR_INVALID_EXTERNAL_HANDLE);
        assert(keep == plain && unmappable.cpu_src == NULL && unmappable.linear_buf == VK_NULL_HANDLE);
        close(plain);
    }
    return 0;
}
'''


RETRY_HARNESS = r'''
#include <assert.h>
#include <stddef.h>

#pragma GCC diagnostic ignored "-Wunused-parameter"
struct wl_event_source { int delay; };
static struct wl_event_source timer, *g_frame_timer = &timer;
static int g_frame_timer_copies, window, paced, scheduled;
struct wl_list { struct wl_list *prev, *next; };
struct surface { struct wl_list link, frames, feedback; int drawn, fired, discarded; };
static struct wl_list g_surfaces;
static void *g_display;
#define wl_container_of(p, s, m) ((__typeof__(s))((char *)(p) - offsetof(__typeof__(*s), m)))
#define wl_list_for_each(p, h, m) \
    for (p = wl_container_of((h)->next, p, m); &p->m != (h); p = wl_container_of(p->m.next, p, m))
static void fire_frames(struct wl_list *l) { struct surface *s = NULL; wl_container_of(l, s, frames)->fired++; }
static unsigned feedback_discard_all(struct wl_list *l) {
    struct surface *s = NULL;
    wl_container_of(l, s, feedback)->discarded++;
    return 1;
}
static void wl_display_flush_clients(void *d) { paced++; }
static void schedule_render(void) { scheduled++; }
static int vkp_has_window(void) { return window; }
static int wl_event_source_timer_update(struct wl_event_source *s, int ms) { s->delay = ms; return 0; }

%(pace)s
%(timer)s

int main(void) {
    struct surface shown = {.drawn = 1}, hidden = {0};
    g_surfaces.next = &shown.link;
    shown.link.next = &hidden.link;
    hidden.link.next = &g_surfaces;
    pace_without_output(1);
    assert(shown.fired == 1 && hidden.fired == 1 && !shown.discarded && hidden.discarded == 1);
    pace_without_output(0);
    assert(shown.fired == 2 && hidden.fired == 2 && shown.discarded == 1 && hidden.discarded == 2);
    paced = 0;
    window = 1;
    g_frame_timer_copies = 1;
    on_frame_timer(NULL);
    assert(paced == 0 && scheduled == 1 && !g_frame_timer_copies && timer.delay == 0);
    on_frame_timer(NULL);
    assert(paced == 1 && scheduled == 2);
    window = 0;
    g_frame_timer_copies = 1;
    on_frame_timer(NULL);
    assert(paced == 2 && scheduled == 2 && !g_frame_timer_copies && timer.delay == 16);
    return 0;
}
'''


def compile_and_run(test, source, tmp, name):
    compiler = shutil.which(os.environ.get("CC", "cc"))
    if not compiler:
        test.fail("A C compiler is required for the linear dma-buf regression tests")
    program = Path(tmp) / name
    command = [
        compiler,
        "-std=c11",
        "-Wall",
        "-Wextra",
        "-Werror",
        "-UNDEBUG",
        "-I",
        str(SRC),
        *vulkan_include_args(),
        str(source),
        "-o",
        str(program),
    ]
    built = subprocess.run(command, capture_output=True, text=True)
    test.assertEqual(built.returncode, 0, built.stdout + built.stderr)
    ran = subprocess.run([str(program)], capture_output=True, text=True, timeout=30)
    test.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)


class VkLinearDmabufTest(unittest.TestCase):
    def test_linear_dmabuf_copy(self):
        with tempfile.TemporaryDirectory(prefix="droiddeck-vk-linear-") as tmp:
            compile_and_run(self, TESTS / "vk_linear_dmabuf_test.c", tmp, "vk-linear-dmabuf")

    def test_readback_orders_general_transition_after_staging_copy(self):
        body = function((SRC / "vk_present.c").read_text(), "vkp_image_readback")
        stage = body.index("stage_linear_buffer(cmd, src);")
        barrier = body.index("vkp_linear_dmabuf_readback_stage(src->in_general)")
        self.assertLess(stage, barrier)
        self.assertIn(".srcAccessMask = vkp_linear_dmabuf_readback_access(src->in_general)", body[stage:barrier])
        self.assertNotIn("CmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT", body)

    def test_modifier_query_needs_drm_modifier_extension(self):
        body = function((SRC / "vk_present.c").read_text(), "vkp_image_import_dmabuf")
        query = re.search(r"const int modifier_sampled = (.*?);", body, re.S)
        self.assertIsNotNone(query, "modifier_sampled not found in vkp_image_import_dmabuf")
        terms = [t.strip() for t in query.group(1).split("&&")]
        self.assertIn("g_drm_modifiers", terms)
        self.assertLess(terms.index("g_drm_modifiers"), terms.index("modifier_importable(img->fmt, modifier, sampled_usage)"))
        self.assertIn("!as_blit_dst", terms)
        self.assertIn("g_vk.GetPhysicalDeviceImageFormatProperties2", terms)

    def test_client_imports_are_not_refused_by_the_layer_guard(self):
        body = function((SRC / "vk_present.c").read_text(), "vkp_image_import_dmabuf")
        self.assertEqual(body.count("vkp_dmabuf_layout_describable("), 1)
        self.assertIn("as_blit_dst && !vkp_dmabuf_layout_describable(", body)

    def test_undescribable_layout_is_refused_before_any_image_is_made(self):
        body = function((SRC / "vk_present.c").read_text(), "vkp_image_import_dmabuf")
        guard = body.index("if (as_blit_dst && !vkp_dmabuf_layout_describable(g_drm_modifiers, modifier))")
        self.assertLess(body.index("dev_init()"), guard)
        self.assertIn("return NULL;", body[guard:body.index("drm_to_vk(drm_format)")])
        self.assertLess(guard, body.index("calloc(1, sizeof(*img))"))
        self.assertLess(guard, body.index("VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT"))

    def test_implicit_client_buffer_takes_the_linear_path_without_drm_modifiers(self):
        body = function((SRC / "vk_present.c").read_text(), "vkp_image_import_dmabuf")
        keep = body.index("const uint64_t client_modifier = modifier;")
        decide = body.index(
            "const int implicit_linear = vkp_implicit_dmabuf_reads_linear(g_drm_modifiers, g_ahb_import,\n"
            "                                                                 modifier == MOD_INVALID, as_blit_dst);")
        relabel = body.index("if (implicit_linear) modifier = VKP_MOD_LINEAR;")
        self.assertLess(keep, decide)
        self.assertLess(decide, relabel)
        refuse = body.index("if (modifier == MOD_INVALID) return NULL;")
        self.assertEqual(body.count("MOD_INVALID"), 2)
        self.assertLess(body.index("dev_init()"), relabel)
        self.assertLess(relabel, refuse)
        self.assertLess(refuse, body.index("as_blit_dst && !vkp_dmabuf_layout_describable("))
        self.assertLess(refuse, body.index("vkp_linear_dmabuf_through_buffer(g_drm_modifiers && importable, modifier, as_blit_dst)"))
        self.assertLess(refuse, body.index("if (stride == 0 && modifier == 0)"))
        self.assertLess(refuse, body.index("image_track_dmabuf(img, fd, drm_format, client_modifier, stride, offset);"))

    def test_implicit_relabel_requires_the_enabled_foreign_queue_family(self):
        vk = (SRC / "vk_present.c").read_text()
        init = vk.index("g_ahb_import = has_ext(exts, ne, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME) &&")
        self.assertIn("has_ext(exts, ne, VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);", vk[init:init + 200])
        enable = vk.index("dev_exts[n_dev_exts++] = VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME;")
        self.assertIn("if (g_ahb_import) {", vk[init:enable])
        self.assertIn("return implicit && !drm_modifiers && queue_foreign && !blit_dst;",
                      (SRC / "vk_linear_dmabuf.h").read_text())

    def test_implicit_client_buffer_never_reaches_modifier_tiling_when_the_buffer_copy_fails(self):
        body = function((SRC / "vk_present.c").read_text(), "vkp_image_import_dmabuf")
        bail = body.index("if (padded_target || !importable || implicit_linear) { free(img); return NULL; }")
        self.assertEqual(body.count("implicit_linear"), 3)
        self.assertLess(body.index("import_linear_dmabuf(img, fd, &linear_copy, linear_size, importable) == 0"), bail)
        self.assertLess(bail, body.index("img->sampled = modifier_sampled;"))
        self.assertLess(bail, body.index("VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT"))
        self.assertLess(bail, body.index("g_vk.CreateImage(g_dev, &ici, NULL, &img->image)"))

    def test_recovery_reimports_an_implicit_client_buffer_as_implicit(self):
        vk = (SRC / "vk_present.c").read_text()
        body = function(vk, "vkp_image_import_dmabuf")
        self.assertEqual(body.count("image_track_dmabuf("), 2)
        self.assertEqual(body.count("image_track_dmabuf(img, fd, drm_format, client_modifier, stride, offset);"), 2)
        self.assertLess(body.index("const uint64_t client_modifier = modifier;"),
                        body.index("if (implicit_linear) modifier = VKP_MOD_LINEAR;"))
        restore = function(vk, "restore_client_image")
        self.assertIn("vkp_image_import_dmabuf(img->source_fd, img->source_drm_format, img->source_modifier,", restore)
        self.assertIn("img->source_modifier = modifier;", function(vk, "image_track_dmabuf"))

    def test_staged_client_image_stays_layer_candidate(self):
        vk = (SRC / "vk_present.c").read_text()
        comp = (SRC / "compositor.c").read_text()
        image = re.search(r"^struct vkp_image \{.*?^\};", vk, re.M | re.S)
        self.assertIsNotNone(image, "struct vkp_image not found in vk_present.c")
        harness = LAYER_HARNESS % {
            "image": image.group(0),
            "foreign": function(vk, "foreign_image"),
            "is_dmabuf": function(vk, "vkp_image_is_dmabuf"),
            "width": function(vk, "vkp_image_width"),
            "height": function(vk, "vkp_image_height"),
            "candidate_skip": function(comp, "note_layer_candidate_skip"),
            "candidate": function(comp, "layer_candidate"),
        }
        with tempfile.TemporaryDirectory(prefix="droiddeck-vk-linear-layer-") as tmp:
            source = Path(tmp) / "layer_candidate_test.c"
            source.write_text(harness)
            compile_and_run(self, source, tmp, "vk-linear-layer")

    def test_layer_import_failure_requests_compositor_fallback(self):
        source = (SRC / "sc_layer.c").read_text()
        game = function(source, "sc_layer_present")
        self.assertRegex(game, r"if \(idx < 0\) \{\s*log_drop\(l\);\s*if \(g_alloc_failed\) return -1;")
        self.assertRegex(function(source, "overlay_slot"),
                         r"if \(\*idx < 0\) \{ log_drop\(l\); return g_alloc_failed \? -1 : 0; \}")
        self.assertIn("overlay_slot(", function(source, "sc_layer_present_overlay"))

    def test_layer_blits_use_the_imported_output_row_pitch(self):
        source = (SRC / "vk_present.c").read_text()
        blit = function(source, "blit_to_layer")
        copy = blit.index("CmdCopyImageToBuffer")
        self.assertLess(blit.index("VkBufferImageCopy copy = dst->linear_copy"), copy)
        self.assertLess(blit.index("VK_ACCESS_TRANSFER_WRITE_BIT, 1"), copy)
        self.assertGreater(blit.index("VK_ACCESS_TRANSFER_WRITE_BIT, 0"), copy)
        for name in ("vkp_blit_images", "pass_finish"):
            self.assertIn("blit_to_layer(", function(source, name))

    def test_driver_without_dmabuf_import_copies_from_the_mapping(self):
        vk = (SRC / "vk_present.c").read_text()
        source = re.search(r"^enum vkp_image_source \{.*?^\};", vk, re.M | re.S)
        self.assertIsNotNone(source, "enum vkp_image_source not found in vk_present.c")
        image = re.search(r"^struct vkp_image \{.*?^\};", vk, re.M | re.S)
        self.assertIsNotNone(image, "struct vkp_image not found in vk_present.c")
        harness = MAPPED_HARNESS % {
            "image": source.group(0) + "\n" + image.group(0),
            "passed": re.search(r"^struct vkp_queue_use \{.*?\};", (SRC / "vk_present.h").read_text(), re.M).group(0) + "\n" +
                      function(vk, "vkp_queue_passed") + "\n" + function(vk, "vkp_queue_wait"),
            "note": function(vk, "vkp_image_note_commit"),
            "memory_type": function(vk, "memory_type"),
            "copy": function(vk, "sync_mapped_dmabuf").replace("static int", "static int g_copy_retry;\nstatic int", 1) + "\n" +
                    "\n".join(function(vk, name) for name in ("copy_mapped_dmabuf", "refresh_linear_dmabuf", "vkp_image_unread", "read_linear_dmabuf_now", "vkp_take_copy_retry")),
            "stage": function(vk, "stage_linear_buffer"),
            "destroy": function(vk, "destroy_image_objects"),
            "map": function(vk, "map_dmabuf_buffer"),
        }
        with tempfile.TemporaryDirectory(prefix="droiddeck-vk-linear-mapped-") as tmp:
            source = Path(tmp) / "mapped_dmabuf_test.c"
            source.write_text(harness)
            compile_and_run(self, source, tmp, "vk-linear-mapped")

    def test_mapping_only_where_the_driver_imports_no_dmabufs(self):
        vk = (SRC / "vk_present.c").read_text()
        init = re.search(r"^\s+g_dmabuf_import = (.*?);", vk, re.M)
        self.assertIsNotNone(init, "g_dmabuf_import is never derived from the device extensions")
        terms = [t.strip() for t in init.group(1).split("&&")]
        self.assertEqual(terms, ['has_ext(exts, ne, "VK_KHR_external_memory_fd")',
                                 'has_ext(exts, ne, "VK_EXT_external_memory_dma_buf")'])
        self.assertIn("static int g_dmabuf_import = 1;", vk)
        body = function(vk, "import_linear_dmabuf")
        self.assertIn("const int mapped = vkp_linear_dmabuf_mapped(importable, img->blit_dst);", body)
        self.assertRegex(body, r"mapped\s*\?\s*map_dmabuf_buffer\(")
        self.assertIn("(end > 0 || mapped) && (end < 0 || (VkDeviceSize)end < need)", body)
        self.assertIn("bind_dmabuf_buffer(img, &dupfd, size)", body)
        imp = function(vk, "vkp_image_import_dmabuf")
        self.assertIn("vkp_linear_dmabuf_through_buffer(g_drm_modifiers && importable, modifier, as_blit_dst)", imp)
        self.assertIn("vkp_padded_linear_target_needs_layout(g_drm_modifiers, modifier, format, w, stride, offset)", imp)

    def test_frames_are_read_before_anything_is_acquired_or_recorded(self):
        vk = (SRC / "vk_present.c").read_text()
        for name, later in (("render_impl", "acquire_image("), ("pass_begin_impl", "BeginCommandBuffer("),
                            ("vkp_pass_begin_generate_t2", "BeginCommandBuffer("),
                            ("vkp_blit_images", "take_wait_fd("), ("vkp_image_readback", "BeginCommandBuffer(")):
            body = function(vk, name)
            self.assertLess(re.search(r"(refresh|read)_linear_dmabuf", body).start(), body.index(later), name)
            self.assertLess(body.index(later), body.index("stage_linear_buffer"), name)

    def test_a_frame_that_was_not_read_is_not_reported_as_shown(self):
        body = function((SRC / "compositor.c").read_text(), "render_scene")
        self.assertRegex(body, r"if \(s->drawn && vkp_image_unread\(surface_image\(s\)\)\) continue;\s*"
                               r"if \(s->drawn\) feedback_present_all\(&s->feedback, t, feedback_refresh_ns\(\), s == uncopied\);")

    def test_a_failed_read_is_tried_again(self):
        body = function((SRC / "compositor.c").read_text(), "render_scene")
        self.assertLess(body.index("const int copy_retry = vkp_take_copy_retry();"), body.index("pace_without_output("))
        self.assertRegex(body, r"pace_without_output\(copy_retry && vkp_has_window\(\)\);\s*\}\s*g_frame_timer_copies = copy_retry != 0;"
                               r"\s*if \(!rendered \|\| copy_retry\) \{\s*if \(!g_frame_timer\)")

    def test_a_copy_retry_leaves_presentation_feedback_waiting(self):
        comp = (SRC / "compositor.c").read_text()
        with tempfile.TemporaryDirectory(prefix="droiddeck-copy-retry-") as tmp:
            source = Path(tmp) / "copy_retry_test.c"
            source.write_text(RETRY_HARNESS % {"pace": function(comp, "pace_without_output"),
                                               "timer": function(comp, "on_frame_timer")})
            compile_and_run(self, source, tmp, "copy-retry")

    def test_every_dmabuf_commit_refreshes_the_mapped_copy(self):
        comp = (SRC / "compositor.c").read_text()
        self.assertIn("vkp_image_note_commit(b->img);", function(comp, "take_dmabuf"))
        self.assertIn("vkp_image_note_commit(db->img);", function(comp, "cursor_publish_buffer"))


if __name__ == "__main__":
    unittest.main()
