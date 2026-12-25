/* libhardware.so 桩库：使自定义 Adreno Turnip 驱动的 DT_NEEDED("libhardware.so") 能在普通 Android App linker namespace 内解析。
 * 注意：仅用于加载自定义驱动，系统 libvulkan.so 加载前绝不预加载它。 */
#include <errno.h>

int hw_get_module(const char *id, const void **module) {
    (void)id;
    if (module) *module = 0;
    return -ENOENT;
}
int hw_get_module_by_class(const char *class_id, const char *inst, const void **module) {
    (void)class_id; (void)inst;
    if (module) *module = 0;
    return -ENOENT;
}
