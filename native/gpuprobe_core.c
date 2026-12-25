/* 墨迹论文 InkIndex 独立子进程 GPU 驱动自检核心（纯 C 实现，无 JNI 依赖，便于宿主机单测）。
 * 独立实现，参考公开 Vulkan 1.4 规范与 Android hwvulkan HAL ABI：
 *  - 系统原厂：dlopen("libvulkan.so") 走 vkGetInstanceProcAddr，绝不预加载桩 libhardware.so
 *  - 自定义驱动：预加载随 App 打包的 libhardware.so 桩库（解析 DT_NEEDED libhardware.so），
 *    优先找 vk_icdGetInstanceProcAddr，若没有则走 HMI -> methods->open("vk0") 取得 hwvulkan_device_t->GetInstanceProcAddr。
 *  - 除枚举物理设备外，还实际尝试 vkCreateDevice 创建逻辑设备，验证驱动真正可用。
 */
#include "gpuprobe_core.h"
#include <dlfcn.h>
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include <stdio.h>
#include <vulkan/vulkan.h>

/* 标准 Android libhardware ABI（仅声明布局，不链接私有库；编译器自动计算对齐） */
struct ink_hw_module_t;
struct ink_hw_device_t;
struct ink_hw_module_methods_t {
    int (*open)(const struct ink_hw_module_t *, const char *, struct ink_hw_device_t **);
};
struct ink_hw_module_t {
    uint32_t tag;
    uint16_t module_api_version;
    uint16_t hal_api_version;
    const char *id;
    const char *name;
    const char *author;
    const struct ink_hw_module_methods_t *methods;
    void *dso;
    uint64_t reserved[27];
};
struct ink_hw_device_t {
    uint32_t tag;
    uint32_t version;
    struct ink_hw_module_t *module;
    uint64_t reserved[12];
    int (*close)(struct ink_hw_device_t *);
};
typedef struct {
    struct ink_hw_device_t common;
    void *EnumerateInstanceExtensionProperties;
    PFN_vkCreateInstance CreateInstance;
    PFN_vkGetInstanceProcAddr GetInstanceProcAddr;
} ink_hwvulkan_device_t;

static void json_escape(const char *src, char *dst, size_t dst_cap) {
    size_t w = 0;
    if (!src) src = "";
    for (const unsigned char *p = (const unsigned char *)src; *p && w + 8 < dst_cap; p++) {
        unsigned char c = *p;
        if (c == '"' || c == '\\') { dst[w++] = '\\'; dst[w++] = (char)c; }
        else if (c == '\n') { dst[w++] = '\\'; dst[w++] = 'n'; }
        else if (c == '\r') { dst[w++] = '\\'; dst[w++] = 'r'; }
        else if (c == '\t') { dst[w++] = '\\'; dst[w++] = 't'; }
        else if (c >= 32) { dst[w++] = (char)c; }
    }
    dst[w] = '\0';
}

static void version_to_str(uint32_t v, char *out, size_t cap) {
    snprintf(out, cap, "%u.%u.%u", VK_API_VERSION_MAJOR(v), VK_API_VERSION_MINOR(v), VK_API_VERSION_PATCH(v));
}

static int probe_common(PFN_vkGetInstanceProcAddr gipa, VkInstance inst,
                        char *out_json, size_t out_cap, const char *backend_label, const char *entry_type) {
    PFN_vkDestroyInstance destroyInst = (PFN_vkDestroyInstance)gipa(inst, "vkDestroyInstance");
    PFN_vkEnumeratePhysicalDevices epd = (PFN_vkEnumeratePhysicalDevices)gipa(inst, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties gpdp = (PFN_vkGetPhysicalDeviceProperties)gipa(inst, "vkGetPhysicalDeviceProperties");
    PFN_vkGetPhysicalDeviceQueueFamilyProperties gqfp = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)gipa(inst, "vkGetPhysicalDeviceQueueFamilyProperties");
    PFN_vkEnumerateDeviceExtensionProperties edep = (PFN_vkEnumerateDeviceExtensionProperties)gipa(inst, "vkEnumerateDeviceExtensionProperties");
    PFN_vkCreateDevice cd = (PFN_vkCreateDevice)gipa(inst, "vkCreateDevice");

    if (!epd || !gpdp) {
        if (destroyInst && inst) destroyInst(inst, NULL);
        char esc[256]; json_escape("缺少 vkEnumeratePhysicalDevices / vkGetPhysicalDeviceProperties 入口", esc, sizeof(esc));
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"symbols\",\"backend\":\"%s\",\"error\":\"%s\"}", backend_label, esc);
        return -1;
    }

    uint32_t nd = 0;
    VkResult r = epd(inst, &nd, NULL);
    if ((r != VK_SUCCESS && r != VK_INCOMPLETE) || nd == 0) {
        if (destroyInst && inst) destroyInst(inst, NULL);
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"enumerate\",\"backend\":\"%s\",\"error\":\"vkEnumeratePhysicalDevices 未找到可用 GPU 设备 (VkResult=%d)\"}", backend_label, (int)r);
        return -1;
    }
    if (nd > 8) nd = 8;
    VkPhysicalDevice pds[8];
    memset(pds, 0, sizeof(pds));
    r = epd(inst, &nd, pds);
    if ((r != VK_SUCCESS && r != VK_INCOMPLETE) || nd == 0) {
        if (destroyInst && inst) destroyInst(inst, NULL);
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"enumerate\",\"backend\":\"%s\",\"error\":\"vkEnumeratePhysicalDevices 获取设备列表失败 (%d)\"}", backend_label, (int)r);
        return -1;
    }

    VkPhysicalDeviceProperties props;
    memset(&props, 0, sizeof(props));
    gpdp(pds[0], &props);

    /* 查找 Graphics Queue 族索引 */
    uint32_t qCount = 0;
    int gfxFamily = -1;
    if (gqfp) {
        gqfp(pds[0], &qCount, NULL);
        if (qCount > 0 && qCount < 256) {
            VkQueueFamilyProperties *qprops = (VkQueueFamilyProperties *)calloc(qCount, sizeof(VkQueueFamilyProperties));
            if (qprops) {
                gqfp(pds[0], &qCount, qprops);
                for (uint32_t i = 0; i < qCount; i++) {
                    if ((qprops[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) != 0) { gfxFamily = (int)i; break; }
                }
                free(qprops);
            }
        }
    }

    /* 真实创建逻辑设备 VkDevice 验证驱动可用性 */
    int deviceCreated = 0;
    int deviceCreateResult = -999;
    if (cd && gfxFamily >= 0) {
        float prio = 1.0f;
        VkDeviceQueueCreateInfo qci;
        memset(&qci, 0, sizeof(qci));
        qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
        qci.queueFamilyIndex = (uint32_t)gfxFamily;
        qci.queueCount = 1;
        qci.pQueuePriorities = &prio;

        VkDeviceCreateInfo dci;
        memset(&dci, 0, sizeof(dci));
        dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
        dci.queueCreateInfoCount = 1;
        dci.pQueueCreateInfos = &qci;

        VkDevice dev = VK_NULL_HANDLE;
        VkResult dr = cd(pds[0], &dci, NULL, &dev);
        deviceCreateResult = (int)dr;
        if (dr == VK_SUCCESS && dev != VK_NULL_HANDLE) {
            deviceCreated = 1;
            PFN_vkGetDeviceProcAddr gdpa = (PFN_vkGetDeviceProcAddr)gipa(inst, "vkGetDeviceProcAddr");
            if (gdpa) {
                PFN_vkDestroyDevice dd = (PFN_vkDestroyDevice)gdpa(dev, "vkDestroyDevice");
                if (dd) dd(dev, NULL);
            }
        }
    }

    char api_v[32], drv_v[32];
    version_to_str(props.apiVersion, api_v, sizeof(api_v));
    snprintf(drv_v, sizeof(drv_v), "%u.%u.%u (0x%08x)",
             VK_API_VERSION_MAJOR(props.driverVersion), VK_API_VERSION_MINOR(props.driverVersion), VK_API_VERSION_PATCH(props.driverVersion), props.driverVersion);

    int ext_count = 0, has_ahb = 0, has_dmabuf = 0, has_memfd = 0;
    if (edep) {
        uint32_t ec = 0;
        if (edep(pds[0], NULL, &ec, NULL) == VK_SUCCESS && ec > 0) {
            if (ec > 2048) ec = 2048;
            VkExtensionProperties *exts = (VkExtensionProperties *)calloc(ec, sizeof(VkExtensionProperties));
            if (exts) {
                uint32_t fetched = ec;
                if (edep(pds[0], NULL, &fetched, exts) == VK_SUCCESS || fetched > 0) {
                    ext_count = (int)fetched;
                    for (uint32_t i = 0; i < fetched && i < ec; i++) {
                        if (strcmp(exts[i].extensionName, "VK_ANDROID_external_memory_android_hardware_buffer") == 0) has_ahb = 1;
                        else if (strcmp(exts[i].extensionName, "VK_EXT_external_memory_dma_buf") == 0) has_dmabuf = 1;
                        else if (strcmp(exts[i].extensionName, "VK_KHR_external_memory_fd") == 0) has_memfd = 1;
                    }
                }
                free(exts);
            }
        }
    }

    char dev_esc[512], drv_esc[128], api_esc[64];
    json_escape(props.deviceName, dev_esc, sizeof(dev_esc));
    json_escape(drv_v, drv_esc, sizeof(drv_esc));
    json_escape(api_v, api_esc, sizeof(api_esc));

    if (destroyInst && inst) destroyInst(inst, NULL);

    snprintf(out_json, out_cap,
        "{\"ok\":true,\"backend\":\"%s\",\"entryType\":\"%s\",\"deviceName\":\"%s\",\"apiVersion\":\"%s\",\"driverVersion\":\"%s\",\"vendorId\":%u,\"deviceId\":%u,\"deviceType\":%u,\"extensionCount\":%d,\"extAhb\":%s,\"extDmabuf\":%s,\"extMemFd\":%s,\"deviceCount\":%u,\"queueFamilyCount\":%u,\"graphicsQueueFamily\":%d,\"deviceCreated\":%s,\"deviceCreateResult\":%d}",
        backend_label, entry_type, dev_esc, api_esc, drv_esc, props.vendorID, props.deviceID, (unsigned)props.deviceType,
        ext_count,
        has_ahb ? "true" : "false", has_dmabuf ? "true" : "false", has_memfd ? "true" : "false",
        nd, qCount, gfxFamily, deviceCreated ? "true" : "false", deviceCreateResult);
    return 0;
}

static int create_inst_and_probe(PFN_vkGetInstanceProcAddr gipa, PFN_vkCreateInstance ci,
                                 char *out_json, size_t out_cap, const char *backend, const char *entry_type) {
    if (!gipa || !ci) {
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"symbols\",\"error\":\"未能获取有效的 vkCreateInstance 函数指针\"}");
        return -1;
    }
    VkApplicationInfo ai;
    memset(&ai, 0, sizeof(ai));
    ai.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    ai.pApplicationName = "InkIndex-GpuProbe";
    ai.applicationVersion = 1;
    ai.pEngineName = "InkIndex";
    ai.engineVersion = 1;
    ai.apiVersion = VK_MAKE_VERSION(1, 1, 0);

    VkInstanceCreateInfo ici;
    memset(&ici, 0, sizeof(ici));
    ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ici.pApplicationInfo = &ai;

    VkInstance inst = VK_NULL_HANDLE;
    VkResult r = ci(&ici, NULL, &inst);
    if (r != VK_SUCCESS || !inst) {
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"create_instance\",\"error\":\"vkCreateInstance 返回 VkResult=%d（内核 KGSL 驱动与所选自定义驱动版本可能不兼容）\"}", (int)r);
        return -1;
    }
    int ret = probe_common(gipa, inst, out_json, out_cap, backend, entry_type);
    if (ret != 0 && out_cap >= 8) {
        /* probe_common 失败时已自行 destroyInstance，这里不重复销毁 */
    }
    return ret;
}

int gpuprobe_system_vulkan(char *out_json, size_t out_cap) {
    /* 系统库绝不预加载桩 libhardware.so */
    void *vklib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!vklib) vklib = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!vklib) {
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"dlopen_sysvk\",\"error\":\"无法打开系统 libvulkan.so\"}");
        return -1;
    }
    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)dlsym(vklib, "vkGetInstanceProcAddr");
    PFN_vkCreateInstance ci = gipa ? (PFN_vkCreateInstance)gipa(NULL, "vkCreateInstance") : NULL;
    /* 独立自检子进程结束前不 dlclose Vulkan 库，避免驱动析构期段错误丢失结果；进程退出由内核统一回收 */
    return create_inst_and_probe(gipa, ci, out_json, out_cap, "system", "system_loader");
}

int gpuprobe_custom_driver(const char *so_path, const char *native_lib_dir, char *out_json, size_t out_cap) {
    if (!so_path || !so_path[0]) {
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"param\",\"error\":\"驱动路径为空\"}");
        return -1;
    }
    void *hwlib = NULL;
    /* 预加载 App 自带 libhardware.so 桩库：优先 nativeLibraryDir 绝对路径 + RTLD_GLOBAL，
     * 确保随后 dlopen Turnip 时 DT_NEEDED("libhardware.so") 绑定到本桩库而非系统私有库，
     * 且桩库导出的 hw_get_module 对 Turnip 可见。 */
    if (native_lib_dir && native_lib_dir[0]) {
        char hwpath[1024];
        snprintf(hwpath, sizeof(hwpath), "%s/libhardware.so", native_lib_dir);
        hwlib = dlopen(hwpath, RTLD_NOW | RTLD_GLOBAL);
    }
    if (!hwlib) {
        hwlib = dlopen("libhardware.so", RTLD_NOW | RTLD_GLOBAL);
    }

    void *lib = dlopen(so_path, RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        const char *e = dlerror();
        char esc[1024]; json_escape(e ? e : "dlopen failed", esc, sizeof(esc));
        snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"dlopen\",\"error\":\"%s\",\"hwStubLoaded\":%s}", esc, hwlib ? "true" : "false");
        return -1;
    }

    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vk_icdGetInstanceProcAddr");
    if (!gipa) gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
    const char *entryType = "icd_gipa";
    void *hdevOpaque = NULL;

    if (!gipa) {
        struct ink_hw_module_t *hmi = (struct ink_hw_module_t *)dlsym(lib, "HMI");
        if (!hmi || !hmi->methods || !hmi->methods->open) {
            snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"symbols\",\"error\":\"驱动库既未导出 vk_icdGetInstanceProcAddr，也未导出有效 HMI 模块\",\"hwStubLoaded\":%s}", hwlib ? "true" : "false");
            dlclose(lib);
            return -1;
        }
        int openRc = hmi->methods->open(hmi, "vk0", (struct ink_hw_device_t **)&hdevOpaque);
        if (openRc != 0 || !hdevOpaque) {
            openRc = hmi->methods->open(hmi, "vulkan", (struct ink_hw_device_t **)&hdevOpaque);
        }
        ink_hwvulkan_device_t *hdev = (ink_hwvulkan_device_t *)hdevOpaque;
        if (openRc != 0 || !hdev || !hdev->GetInstanceProcAddr) {
            snprintf(out_json, out_cap, "{\"ok\":false,\"stage\":\"hal_open\",\"error\":\"Vulkan HAL HMI open 失败 (rc=%d)\"}", openRc);
            dlclose(lib);
            return -1;
        }
        gipa = hdev->GetInstanceProcAddr;
        PFN_vkCreateInstance ci = (PFN_vkCreateInstance)gipa(NULL, "vkCreateInstance");
        if (!ci) ci = hdev->CreateInstance;
        entryType = "hwvulkan_hmi";
        /* 不在子进程内 dlclose 或 close HAL 句柄：独立进程结束即由内核完整回收，规避 Mesa 析构崩溃 */
        return create_inst_and_probe(gipa, ci, out_json, out_cap, "turnip_hal", entryType);
    }

    PFN_vkCreateInstance ci = (PFN_vkCreateInstance)gipa(NULL, "vkCreateInstance");
    return create_inst_and_probe(gipa, ci, out_json, out_cap, "turnip_icd", entryType);
}
