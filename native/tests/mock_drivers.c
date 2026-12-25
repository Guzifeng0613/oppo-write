#include <stdlib.h>
/* 仅用于宿主机本地验证探针加载链路的模拟驱动（绝不打包进 APK） */
#include <stdint.h>
#include <string.h>
#include <stdio.h>

struct ink_hw_module_t;
struct ink_hw_device_t;
struct ink_hw_module_methods_t { int (*open)(const struct ink_hw_module_t *, const char *, struct ink_hw_device_t **); };
struct ink_hw_module_t { uint32_t tag; uint16_t module_api_version, hal_api_version; const char *id, *name, *author; const struct ink_hw_module_methods_t *methods; void *dso; uint64_t reserved[27]; };
struct ink_hw_device_t { uint32_t tag, version; struct ink_hw_module_t *module; uint64_t reserved[12]; int (*close)(struct ink_hw_device_t *); };
typedef struct { struct ink_hw_device_t common; void *eiep; void *ci; void *gipa; } mock_vkdev_t;

static int fake_createInstance(const void *ci, const void *alloc, void **inst) { *inst = (void*)0x1234; return 0; }
static void fake_destroyInstance(void *inst, const void *alloc) {}
static int fake_enumPhysDev(void *inst, uint32_t *cnt, void **devs) {
    if (!devs) { *cnt = 1; return 0; }
    devs[0] = (void*)0x5678; *cnt = 1; return 0;
}
typedef struct { uint32_t apiVersion, driverVersion, vendorID, deviceID, deviceType; char deviceName[256]; char pipelineCacheUUID[16]; uint32_t limits[256]; uint32_t sparse[10]; } mock_props_t;
static void fake_getProps(void *pd, mock_props_t *p) { memset(p, 0, sizeof(*p)); p->apiVersion = (1u<<22)|(4u<<12)|370u; p->driverVersion = 27u; p->vendorID = 0x5143; strcpy(p->deviceName, "Adreno (TM) 840 Mock"); }
static void fake_getQueueProps(void *pd, uint32_t *cnt, void *props) { if (!props) *cnt = 1; else ((uint32_t*)props)[2] = 0x1; } /* queueFlags offset 8? 简单处理见下 */
typedef struct { uint32_t queueFlags; uint32_t queueCount; uint32_t timestampValidBits; uint32_t minImageTransferGranularity[3]; } mock_qprops_t;
static void fake_getQProps2(void *pd, uint32_t *cnt, mock_qprops_t *props) { if (!props) { *cnt = 2; } else { *cnt = 2; props[0].queueFlags = 0x2; props[0].queueCount = 4; props[1].queueFlags = 0x1; props[1].queueCount = 2; } }
static int fake_enumExts(void *pd, const char *layer, uint32_t *cnt, void *props) { *cnt = 0; return 0; }
static int fake_createDevice(void *pd, const void *dci, const void *alloc, void **dev) { *dev = (void*)0x9999; return 0; }
static void fake_destroyDevice(void *dev, const void *alloc) {}

static void *fake_gipa(void *inst, const char *name) {
    if (strcmp(name, "vkCreateInstance") == 0) return (void*)fake_createInstance;
    if (strcmp(name, "vkDestroyInstance") == 0) return (void*)fake_destroyInstance;
    if (strcmp(name, "vkEnumeratePhysicalDevices") == 0) return (void*)fake_enumPhysDev;
    if (strcmp(name, "vkGetPhysicalDeviceProperties") == 0) return (void*)fake_getProps;
    if (strcmp(name, "vkGetPhysicalDeviceQueueFamilyProperties") == 0) return (void*)fake_getQProps2;
    if (strcmp(name, "vkEnumerateDeviceExtensionProperties") == 0) return (void*)fake_enumExts;
    if (strcmp(name, "vkCreateDevice") == 0) return (void*)fake_createDevice;
    if (strcmp(name, "vkGetDeviceProcAddr") == 0) return (void*)fake_gipa;
    if (strcmp(name, "vkDestroyDevice") == 0) return (void*)fake_destroyDevice;
    return 0;
}

#ifdef BUILD_ICD_MOCK
__attribute__((visibility("default"))) void *vk_icdGetInstanceProcAddr(void *inst, const char *name) { return fake_gipa(inst, name); }
#else
static int mock_close(struct ink_hw_device_t *d) { return 0; }
static int mock_open(const struct ink_hw_module_t *m, const char *id, struct ink_hw_device_t **out) {
    if (!id || strcmp(id, "vk0") != 0) return -1; /* 模拟真实驱动只认 "vk0" */
    mock_vkdev_t *dev = (mock_vkdev_t*)calloc(1, sizeof(mock_vkdev_t));
    dev->common.tag = 0x485756; /* 'HWV' */
    dev->common.close = mock_close;
    dev->ci = (void*)fake_createInstance;
    dev->gipa = (void*)fake_gipa;
    *out = (struct ink_hw_device_t*)dev;
    return 0;
}
static struct ink_hw_module_methods_t methods = { mock_open };
__attribute__((visibility("default"))) struct ink_hw_module_t HMI = {
    .tag = 0x4841574d, .module_api_version = 1, .hal_api_version = 1,
    .id = "vulkan", .name = "Mock Turnip HMI", .author = "test", .methods = &methods
};
#endif
