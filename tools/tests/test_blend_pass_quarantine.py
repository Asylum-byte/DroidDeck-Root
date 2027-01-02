"""blend_pass.c as it is, with a fake GPU: a cache entry is replaced once its own frames are done, and kept while that is unknown."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

if __package__:
    from .test_framegen_queue import HEADERS, SRC
    from .test_vk_terminal_callers import vulkan_include
else:
    from test_framegen_queue import HEADERS, SRC
    from test_vk_terminal_callers import vulkan_include

HARNESS = r'''
#include "blend_pass.c"
#include <assert.h>

struct vk_api g_vk;
static int unknown, settles, views_made, views_destroyed, sets_made, sets_freed, fbs_made, fbs_destroyed;
static uintptr_t next_handle = 1000;
static uint64_t sent, done, waited;   /* passes, and the last one that was waited for */

void vkp_queue_settle(void) { settles++; if (!unknown) done = sent; }
struct vkp_queue_use vkp_queue_next(void) { return (struct vkp_queue_use){sent + 1, 0}; }
int vkp_queue_wait(struct vkp_queue_use use) {
    waited = use.in;
    if (!unknown && done < use.in) done = use.in;
    return done >= use.in;
}
int vkp_completion_unknown(void) { return unknown; }
const char *vkp_gpu_name(void) { return "test"; }
void droiddeck_log(const char *tag, const char *fmt, ...) {}

static VkResult create_view(VkDevice d, const VkImageViewCreateInfo *i, const VkAllocationCallbacks *a, VkImageView *v) {
    views_made++; *v = (VkImageView)next_handle++; return VK_SUCCESS;
}
static void destroy_view(VkDevice d, VkImageView v, const VkAllocationCallbacks *a) { views_destroyed++; }
static VkResult alloc_sets(VkDevice d, const VkDescriptorSetAllocateInfo *i, VkDescriptorSet *s) {
    sets_made++; *s = (VkDescriptorSet)next_handle++; return VK_SUCCESS;
}
static VkResult free_sets(VkDevice d, VkDescriptorPool p, uint32_t n, const VkDescriptorSet *s) { sets_freed++; return VK_SUCCESS; }
static void update_sets(VkDevice d, uint32_t n, const VkWriteDescriptorSet *w, uint32_t c, const VkCopyDescriptorSet *cp) {}
static VkResult create_fb(VkDevice d, const VkFramebufferCreateInfo *i, const VkAllocationCallbacks *a, VkFramebuffer *f) {
    fbs_made++; *f = (VkFramebuffer)next_handle++; return VK_SUCCESS;
}
static void destroy_fb(VkDevice d, VkFramebuffer f, const VkAllocationCallbacks *a) { fbs_destroyed++; }

static void next_frame(void) { sent++; blendp_begin_frame(); }

int main(void) {
    g_vk.CreateImageView = create_view; g_vk.DestroyImageView = destroy_view;
    g_vk.AllocateDescriptorSets = alloc_sets; g_vk.FreeDescriptorSets = free_sets; g_vk.UpdateDescriptorSets = update_sets;
    g_vk.CreateFramebuffer = create_fb; g_vk.DestroyFramebuffer = destroy_fb;
    blendp_bind_device((VkDevice)1);
    const VkFormat fmt = VK_FORMAT_R8G8B8A8_UNORM;
    for (int i = 0; i < NSRC; i++)
        assert(src_ensure((VkImage)(uintptr_t)(100 + i), fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    for (int i = 0; i < NDST; i++)
        assert(dst_ensure((VkImage)(uintptr_t)(200 + i), fmt, 64, 64, (VkRenderPass)2));
    next_frame();
    blendp_begin_frame();

    /* Every entry is full and old: a new image would take the oldest one's place. With completion unknown, that entry
     * stays as it is, and nothing new is made over it. */
    unknown = 1;
    const int views = views_made, sets = sets_made, fbs = fbs_made;
    __typeof__(g_src) src_before; __typeof__(g_dst) dst_before;
    memcpy(src_before, g_src, sizeof(g_src)); memcpy(dst_before, g_dst, sizeof(g_dst));
    assert(src_ensure((VkImage)(uintptr_t)999, fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) == VK_NULL_HANDLE);
    assert(dst_ensure((VkImage)(uintptr_t)998, fmt, 64, 64, (VkRenderPass)2) == VK_NULL_HANDLE);
    assert(waited == 1 && !settles && views_made == views && sets_made == sets && fbs_made == fbs);
    assert(!views_destroyed && !sets_freed && !fbs_destroyed);
    assert(!memcmp(src_before, g_src, sizeof(g_src)) && !memcmp(dst_before, g_dst, sizeof(g_dst)));

    /* Once completion is known again, the entry is released and replaced. */
    unknown = 0;
    assert(src_ensure((VkImage)(uintptr_t)999, fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    assert(dst_ensure((VkImage)(uintptr_t)998, fmt, 64, 64, (VkRenderPass)2));
    assert(views_destroyed == 2 && sets_freed == 1 && fbs_destroyed == 1 && views_made == views + 2);

    /* Only the frame that last drew the oldest entry is waited for: later frames stay on their way. */
    next_frame();
    for (int i = 1; i < NSRC; i++)
        assert(src_ensure((VkImage)(uintptr_t)(100 + i), fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    for (int i = 1; i < NDST; i++)
        assert(dst_ensure((VkImage)(uintptr_t)(200 + i), fmt, 64, 64, (VkRenderPass)2));
    const uint64_t last_drawn = sent;   /* with 998 and 999, which are the oldest now */
    next_frame();
    next_frame();
    assert(src_ensure((VkImage)(uintptr_t)997, fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) && waited == last_drawn);
    waited = 0;
    assert(dst_ensure((VkImage)(uintptr_t)996, fmt, 64, 64, (VkRenderPass)2) && waited == last_drawn);
    assert(!settles && done == last_drawn && sent > done && views_destroyed == 4);
    /* One that was drawn again since then is waited for up to that frame. */
    next_frame();
    for (int i = 1; i < NSRC; i++)
        assert(src_ensure((VkImage)(uintptr_t)(100 + i), fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    next_frame();
    assert(src_ensure((VkImage)(uintptr_t)997, fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    const uint64_t drawn_again = sent;
    next_frame();
    assert(src_ensure((VkImage)(uintptr_t)995, fmt, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) && waited == drawn_again);
    assert(!settles && sent > done);

    /* An image that is about to be destroyed waits for every queued frame. */
    blendp_forget_image((VkImage)(uintptr_t)995);
    blendp_forget_image((VkImage)(uintptr_t)996);
    assert(settles == 2 && done == sent && views_destroyed == 7);
    return 0;
}
'''


class BlendPassQuarantineTest(unittest.TestCase):
    def test_a_kept_cache_entry_is_not_replaced(self):
        headers = vulkan_include()
        compiler = shutil.which(os.environ.get('CC', 'cc'))
        if headers is None or not compiler:
            self.skipTest('A host C compiler and Vulkan headers (NDK or system) are required')
        with tempfile.TemporaryDirectory(prefix='droiddeck-blend-quarantine-') as tmp:
            folder = Path(tmp)
            for name, text in HEADERS.items():
                (folder / name).parent.mkdir(parents=True, exist_ok=True)
                (folder / name).write_text(text)
            (folder / 'harness.c').write_text(HARNESS)
            binary = folder / 'blend'
            built = subprocess.run([compiler, '-std=gnu11', '-Wall', '-Wno-unused-function', '-Wno-unused-parameter',
                                    '-UNDEBUG', '-I', str(folder), '-idirafter', str(headers), '-I', str(SRC),
                                    str(folder / 'harness.c'), '-o', str(binary)], capture_output=True, text=True)
            self.assertEqual(built.returncode, 0, built.stdout + built.stderr)
            ran = subprocess.run([str(binary)], capture_output=True, text=True, timeout=10)
            self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)


if __name__ == '__main__':
    unittest.main()
