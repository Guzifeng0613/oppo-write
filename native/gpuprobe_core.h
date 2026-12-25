#ifndef INKINDEX_GPUPROBE_CORE_H
#define INKINDEX_GPUPROBE_CORE_H
#include <stddef.h>

/* 探测系统原厂 Vulkan 驱动，输出 JSON 到 out_json（写入成功返回 0，失败返回 -1）。 */
int gpuprobe_system_vulkan(char *out_json, size_t out_cap);

/* 在独立子进程中加载自定义驱动（自动兼容 Vulkan ICD vk_icdGetInstanceProcAddr 与 Android hwvulkan HMI 两种入口），
 * 输出 JSON 到 out_json。native_lib_dir 用于定位随 APK 打包的 libhardware.so 桩库。 */
int gpuprobe_custom_driver(const char *so_path, const char *native_lib_dir, char *out_json, size_t out_cap);

#endif
