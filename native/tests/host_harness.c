#include <stdio.h>
#include <string.h>
#include <assert.h>
#include "../gpuprobe_core.h"
int main(int argc, char **argv) {
    assert(argc >= 3);
    char buf[8192];
    int r1 = gpuprobe_custom_driver(argv[1], "", buf, sizeof(buf));
    printf("[ICD_MOCK] rc=%d json=%s\n", r1, buf);
    assert(r1 == 0);
    assert(strstr(buf, "\"ok\":true") != NULL);
    assert(strstr(buf, "\"entryType\":\"icd_gipa\"") != NULL);
    assert(strstr(buf, "\"deviceCreated\":true") != NULL);
    assert(strstr(buf, "\"graphicsQueueFamily\":1") != NULL);

    int r2 = gpuprobe_custom_driver(argv[2], "", buf, sizeof(buf));
    printf("[HMI_MOCK] rc=%d json=%s\n", r2, buf);
    assert(r2 == 0);
    assert(strstr(buf, "\"ok\":true") != NULL);
    assert(strstr(buf, "\"entryType\":\"hwvulkan_hmi\"") != NULL);
    assert(strstr(buf, "\"deviceCreated\":true") != NULL);
    assert(strstr(buf, "\"graphicsQueueFamily\":1") != NULL);

    int r3 = gpuprobe_custom_driver("/nonexistent/libfake.so", "", buf, sizeof(buf));
    printf("[MISSING_SO] rc=%d json=%s\n", r3, buf);
    assert(r3 != 0);
    assert(strstr(buf, "\"ok\":false") != NULL);

    int r4 = gpuprobe_custom_driver(argv[0], "", buf, sizeof(buf)); /* 非驱动普通二进制 */
    printf("[NON_DRIVER] rc=%d json=%s\n", r4, buf);
    assert(r4 != 0);
    printf("ALL HOST NATIVE PROBE TESTS PASSED!\n");
    return 0;
}
