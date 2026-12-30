"""Which LSFG chain the engine builds when one cannot be built: lsfg_engine.cpp as it is, with chains that only say so."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

if __package__:
    from .test_vk_terminal_callers import vulkan_include
else:
    from test_vk_terminal_callers import vulkan_include

LSFG = Path(__file__).resolve().parents[2] / 'app/src/main/cpp/framegen/lsfg'

HEADERS = {
    'android/log.h': '''#pragma once
enum { ANDROID_LOG_INFO = 4, ANDROID_LOG_WARN = 5 };
inline int __android_log_print(int, const char*, const char*, ...) { return 0; }
''',
    'lsfg_common.hpp': '''#pragma once
#include <cstdint>
#include <vulkan/vulkan.h>
namespace lsfg {
constexpr size_t LSFG_MAX_TARGETS = 8;
struct Device {
    Device() = default;
    Device(VkDevice, VkPhysicalDevice) {}
};
struct LsfgImage {
    VkExtent2D extent{};
    VkImage Handle() const { return VK_NULL_HANDLE; }
    VkExtent2D Extent() const { return extent; }
    VkImageLayout Layout() const { return VK_IMAGE_LAYOUT_GENERAL; }
    void SetLayout(VkImageLayout) {}
};
}
''',
    'lsfg_vkd.h': '''#pragma once
#include <vulkan/vulkan.h>
namespace lsfg {
struct LsfgVkDispatch { PFN_vkCmdPipelineBarrier CmdPipelineBarrier; PFN_vkCmdCopyImage CmdCopyImage; };
inline LsfgVkDispatch vkd{};
inline bool lsfgVkdReady() { return true; }
}
''',
    'lsfg_shaders.hpp': '''#pragma once
#include <string>
#include "lsfg_common.hpp"
namespace lsfg {
struct LsfgShaders {
    LsfgShaders(const Device&, const std::string&, uint32_t) {}
    bool IsValid() const { return true; }
    bool HasLsfg4() const { return true; }
};
}
''',
    'chains.hpp': '''#pragma once
#include <string>
#include <vector>
#include "lsfg_shaders.hpp"
// The chains asked for, in order ("npu4": LSFG 4 for the NPU), and those that cannot be built.
inline std::vector<std::string> asked, broken;
inline bool build(const char* name) {
    asked.push_back(name);
    for (const std::string& b : broken) if (b == name) return false;
    return true;
}
''',
    'lsfg_chain.hpp': '''#pragma once
#include "chains.hpp"
namespace lsfg {
struct LsfgChain {
    LsfgImage image;
    bool valid;
    LsfgChain(const Device&, const LsfgShaders&, VkExtent2D extent, VkFormat, float, VkExtent2D, bool npu, bool lsfg4)
        : image{extent}, valid(build(npu ? lsfg4 ? "npu4" : "npu3" : lsfg4 ? "gpu4 as npu's" : "gpu3")) {}
    bool Valid() const { return valid; }
    LsfgImage& FlowLevel(size_t) { return image; }
    LsfgImage& Input(uint64_t) { return image; }
    void DispatchShared(VkCommandBuffer, uint64_t) {}
    void SetTarget(const Device&, size_t, size_t, uint32_t, VkImageView) {}
    void DispatchGeneration(VkCommandBuffer, uint64_t, size_t, size_t, uint32_t, VkImage, VkExtent2D) {}
    void ForgetTargets() {}
};
}
''',
    'lsfg4_chain.hpp': '''#pragma once
#include "chains.hpp"
namespace lsfg {
struct Lsfg4Chain {
    LsfgImage image;
    bool valid;
    Lsfg4Chain(const Device&, const LsfgShaders&, VkExtent2D extent, VkFormat, float) : image{extent}, valid(build("gpu4")) {}
    bool Valid() const { return valid; }
    VkExtent2D FlowExtent() const { return image.extent; }
    LsfgImage& Input(uint64_t) { return image; }
    void DispatchShared(VkCommandBuffer, uint64_t) {}
    bool SetTarget(const Device&, size_t, size_t, uint32_t, VkImageView) { return true; }
    bool DispatchGeneration(VkCommandBuffer, uint64_t, size_t, size_t, uint32_t, VkImage, VkExtent2D) { return true; }
    void ForgetTargets() {}
};
}
''',
    'lsfg_npu_host.hpp': '''#pragma once
#include "lsfg_common.hpp"
struct lsfg_npu_t2_buf;
namespace lsfg {
class LsfgChain;
class LsfgShaders;
struct NpuHost {
    bool on{}, settled = true;
    void init(const Device&) {}
    void configure(bool enable, const char*, const char*) { on = enable; }
    bool enabled() const { return on; }
    bool detach() { return settled; }
    void release() {}
    void ensure(LsfgChain*, VkExtent2D, const LsfgShaders&, VkFormat) {}
    VkExtent2D fit(VkExtent2D, VkExtent2D, bool) { return {}; }
    void setFlowPercent(int) {}
    void configureBudget(uint32_t, uint32_t, float) {}
    uint32_t genCap() const { return 3; }
    bool queues() const { return false; }
    uint32_t fitRefresh(uint32_t planned, float) const { return planned; }
    bool queueFrame(VkCommandBuffer, VkImage, uint64_t, uint32_t, bool, uint32_t, uint32_t) { return false; }
    uint32_t frame(VkCommandBuffer, VkImage, uint64_t, uint32_t, bool, bool, const VkImage*, const VkImageView*, uint32_t,
                   uint32_t) { return 0; }
    bool t2Submit(const lsfg_npu_t2_buf*, VkFence, VkExtent2D, uint32_t, uint32_t) { return false; }
    void frameDone() {}
    void forgetTargets() {}
};
}
''',
    'main.cpp': r'''#include <cstdio>
#include <cstring>
#include "chains.hpp"
#include "lsfg4_chain.hpp"
#include "lsfg_chain.hpp"
#include "lsfg_engine.h"
using namespace lsfg;
/* main.cpp <chains that cannot be built, or -> <steps>: each step sets the NPU (n, g), the model (3, 4), makes it unknown whether
 * the GPU is through with its work (u), or changes nothing (.), and prepares one frame. Prints the chains that each frame built,
 * and "off" when it has none to generate with. */
int main(int, char** argv) {
    for (char* b = std::strtok(argv[1], ","); b; b = std::strtok(nullptr, ",")) broken.push_back(b);
    Engine engine;
    if (!engine.init((VkDevice)(uintptr_t)1, (VkPhysicalDevice)(uintptr_t)1, "cache")) return 2;
    uint32_t model = kModelLsfg4;
    for (const char* step = argv[2]; *step; step++) {
        if (*step == 'n' || *step == 'g') engine.configureNpu(*step == 'n', "", "");
        if (*step == '3' || *step == '4') model = *step == '4' ? kModelLsfg4 : kModelLsfg31;
        if (*step == 'u') engine.npu().settled = false;
        engine.configure(2, 0, 0.8f, 120, model);
        asked.clear();
        const bool ready = engine.prepare(1920, 1080, VK_FORMAT_R8G8B8A8_UNORM);
        std::printf("%c", *step);
        for (const std::string& a : asked) std::printf(" %s", a.c_str());
        std::printf("%s\n", ready ? "" : " off");
    }
}
''',
}


class LsfgEngineFallbackTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        headers = vulkan_include()
        cxx = shutil.which(os.environ.get('CXX', 'c++'))
        if headers is None or not cxx:
            raise unittest.SkipTest('A host C++ compiler and Vulkan headers (NDK or system) are required')
        tmp = tempfile.TemporaryDirectory(prefix='droiddeck-lsfg-engine-')
        cls.addClassCleanup(tmp.cleanup)
        tmp = Path(tmp.name)
        (tmp / 'android').mkdir()
        for name, text in HEADERS.items():
            (tmp / name).write_text(text)
        for file in ('lsfg_engine.cpp', 'lsfg_engine.h', 'lsfg_dll.h', 'lsfg_governor.cpp', 'lsfg_governor.h', 'lsfg_pacer.cpp',
                     'lsfg_pacer.hpp'):
            shutil.copy(LSFG / file, tmp)
        cls.binary = tmp / 'engine'
        built = subprocess.run([cxx, '-std=c++20', '-g', '-Wall', '-Wextra', '-Wno-unused-parameter', '-I', str(tmp),
                                '-idirafter', str(headers), str(tmp / 'main.cpp'), str(tmp / 'lsfg_engine.cpp'),
                                str(tmp / 'lsfg_governor.cpp'), str(tmp / 'lsfg_pacer.cpp'), '-o', str(cls.binary)],
                               capture_output=True, text=True)
        if built.returncode:
            raise AssertionError(built.stdout + built.stderr)

    def built(self, broken, steps):
        ran = subprocess.run([str(self.binary), broken, steps], capture_output=True, text=True, timeout=30)
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        return ran.stdout.splitlines()

    def test_each_mode_has_its_own_lsfg4_chain(self):
        self.assertEqual(self.built('-', 'g.n.g'), ['g gpu4', '.', 'n npu4', '.', 'g gpu4'])

    def test_lsfg4_comes_back_when_the_npu_that_could_not_run_it_goes_off(self):
        self.assertEqual(self.built('npu4', 'n.g.'), ['n npu4 npu3', '.', 'g gpu4', '.'])

    def test_lsfg4_is_tried_on_the_npu_when_the_gpu_could_not_run_it(self):
        self.assertEqual(self.built('gpu4', 'g.n.'), ['g gpu4 gpu3', '.', 'n npu4', '.'])

    def test_a_chain_that_failed_is_tried_again_only_for_a_new_choice_of_model_or_npu(self):
        self.assertEqual(self.built('npu4', 'n.nn3.4.g.n.'),
                         ['n npu4 npu3', '.', 'n', 'n', '3', '.', '4 npu4 npu3', '.', 'g gpu4', '.', 'n npu4 npu3', '.'])

    def test_generation_comes_back_when_neither_chain_could_be_built_for_the_npu(self):
        self.assertEqual(self.built('npu4,npu3', 'n.g.n.'),
                         ['n npu4 npu3 off', '. off', 'g gpu4', '.', 'n npu4 npu3 off', '. off'])
        self.assertEqual(self.built('gpu4,gpu3', 'g.n.'), ['g gpu4 gpu3 off', '. off', 'n npu4', '.'])

    def test_nothing_is_built_while_the_gpu_may_still_use_the_last_chain(self):
        self.assertEqual(self.built('-', 'nugn.'), ['n npu4', 'u', 'g off', 'n off', '. off'])


if __name__ == '__main__':
    unittest.main()
