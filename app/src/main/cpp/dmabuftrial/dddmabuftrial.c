#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include "../waylandcomp/src/dmabuf_trial.h"

enum { IMPORTED = 0, REFUSED = 1, UNUSABLE = 2 };

static int has_extension(PFN_vkEnumerateDeviceExtensionProperties list, VkPhysicalDevice pd, const char *name) {
    uint32_t n = 0;
    if (list(pd, NULL, &n, NULL) != VK_SUCCESS || !n) return 0;
    VkExtensionProperties *all = calloc(n, sizeof(*all));
    if (!all) return 0;
    int found = 0;
    if (list(pd, NULL, &n, all) >= 0)
        for (uint32_t i = 0; i < n && !found; i++) found = !strcmp(all[i].extensionName, name);
    free(all);
    return found;
}

static int trial(uint64_t size, int written) {
    void *lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) return UNUSABLE;
    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
    PFN_vkCreateInstance create_instance = gipa ? (PFN_vkCreateInstance)gipa(NULL, "vkCreateInstance") : NULL;
    if (!create_instance) return UNUSABLE;
    const VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_3};
    const VkInstanceCreateInfo ici = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app};
    VkInstance instance = VK_NULL_HANDLE;
    if (create_instance(&ici, NULL, &instance) != VK_SUCCESS) return UNUSABLE;
#define INSTANCE(n) PFN_vk##n n = (PFN_vk##n)gipa(instance, "vk" #n); if (!n) return UNUSABLE
    INSTANCE(EnumeratePhysicalDevices);
    INSTANCE(EnumerateDeviceExtensionProperties);
    INSTANCE(GetPhysicalDeviceMemoryProperties);
    INSTANCE(CreateDevice);
    INSTANCE(GetDeviceProcAddr);
    uint32_t count = 1;
    VkPhysicalDevice pd = VK_NULL_HANDLE;
    if (EnumeratePhysicalDevices(instance, &count, &pd) < 0 || !count) return UNUSABLE;
    if (!has_extension(EnumerateDeviceExtensionProperties, pd, VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME)) return REFUSED;
    const char *const names[] = {VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME};
    const float priority = 1.0f;
    const VkDeviceQueueCreateInfo qci = {.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueCount = 1,
                                         .pQueuePriorities = &priority};
    const VkDeviceCreateInfo dci = {.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1,
                                    .pQueueCreateInfos = &qci, .enabledExtensionCount = 1,
                                    .ppEnabledExtensionNames = names};
    VkDevice dev = VK_NULL_HANDLE;
    if (CreateDevice(pd, &dci, NULL, &dev) != VK_SUCCESS) return UNUSABLE;
#define DEVICE(n) PFN_vk##n n = (PFN_vk##n)GetDeviceProcAddr(dev, "vk" #n)
    DEVICE(CreateBuffer);
    DEVICE(DestroyBuffer);
    DEVICE(GetBufferMemoryRequirements);
    DEVICE(AllocateMemory);
    DEVICE(FreeMemory);
    DEVICE(BindBufferMemory);
    DEVICE(GetMemoryFdPropertiesKHR);
    if (!CreateBuffer || !DestroyBuffer || !GetBufferMemoryRequirements || !AllocateMemory || !FreeMemory || !BindBufferMemory)
        return UNUSABLE;
    const VkExternalMemoryBufferCreateInfo ext = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_BUFFER_CREATE_INFO,
                                                  .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT};
    const VkBufferCreateInfo bci = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .pNext = &ext, .size = size,
                                    .usage = written ? VK_BUFFER_USAGE_TRANSFER_DST_BIT : VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                                    .sharingMode = VK_SHARING_MODE_EXCLUSIVE};
    VkBuffer buffer = VK_NULL_HANDLE;
    if (CreateBuffer(dev, &bci, NULL, &buffer) != VK_SUCCESS) return REFUSED;
    uint32_t allowed = 0xffffffff;
    VkMemoryFdPropertiesKHR fp = {.sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR};
    if (GetMemoryFdPropertiesKHR &&
        GetMemoryFdPropertiesKHR(dev, VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT, DD_DMABUF_TRIAL_FD, &fp) == VK_SUCCESS)
        allowed = fp.memoryTypeBits;
    VkPhysicalDeviceMemoryProperties props;
    GetPhysicalDeviceMemoryProperties(pd, &props);
    VkMemoryRequirements req;
    GetBufferMemoryRequirements(dev, buffer, &req);
    uint32_t type = 0;
    while (type < props.memoryTypeCount && !(req.memoryTypeBits & allowed & (1u << type))) type++;
    if (type == props.memoryTypeCount) return REFUSED;
    const VkImportMemoryFdInfoKHR imp = {.sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR,
                                         .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT,
                                         .fd = DD_DMABUF_TRIAL_FD};
    const VkMemoryDedicatedAllocateInfo ded = {.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO, .pNext = &imp,
                                               .buffer = buffer};
    const VkMemoryAllocateInfo mai = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &ded,
                                      .allocationSize = req.size, .memoryTypeIndex = type};
    VkDeviceMemory memory = VK_NULL_HANDLE;
    if (AllocateMemory(dev, &mai, NULL, &memory) != VK_SUCCESS) return REFUSED;
    if (BindBufferMemory(dev, buffer, memory, 0) != VK_SUCCESS) return REFUSED;
    DestroyBuffer(dev, buffer, NULL);
    FreeMemory(dev, memory, NULL);
    return IMPORTED;
}

int main(int argc, char **argv) {
    static const int faults[] = {SIGSEGV, SIGBUS, SIGABRT, SIGILL, SIGFPE, SIGTRAP, SIGSYS};
    for (unsigned i = 0; i < sizeof(faults) / sizeof(faults[0]); i++) signal(faults[i], SIG_DFL);
    const long top = sysconf(_SC_OPEN_MAX);
    for (int fd = DD_DMABUF_TRIAL_ALIVE_FD + 1; fd < (top > 0 && top < 4096 ? top : 4096); fd++) close(fd);
    const uint64_t size = argc > 2 ? strtoull(argv[1], NULL, 10) : 0;
    _exit(size ? trial(size, !strcmp(argv[2], "write")) : UNUSABLE);
}
