package com.guzifeng.oppowrite.gpu

import org.json.JSONObject

/** 驱动商店中的一个可安装资产项（内置包或在线包）。 */
data class DriverAsset(
    val key: String,                 // 唯一安装槽位 ID（同一 key 重复安装视为覆盖该版本变体）
    val variant: String,             // 例如 A8xx / Banners-AIO / Standard / 8G2-OneUI
    val slug: String,
    val name: String,                // 原始 zip 文件名
    val url: String,                 // 在线下载地址（内置包可为空）
    val sha256: String,              // 必须 SHA-256 强校验
    val size: Long,
    val tag: String,                 // 版本 tag，例如 v27.0.0-20261225-r2
    val date: String,
    val isBundled: Boolean,          // 是否随 APK 内置（离线秒装）
    val bundledAssetPath: String,    // assets 内路径（如 drivers/xxx.zip），非内置为 ""
    val description: String,
    val family: String = "turnip"
) {
    fun toMetaJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("variant", variant)
        put("slug", slug)
        put("name", name)
        put("url", url)
        put("expectedSha256", sha256)
        put("size", size)
        put("tag", tag)
        put("date", date)
        put("isBundled", isBundled)
        put("description", description)
        put("family", family)
    }

    companion object {
        fun fromMetaJson(o: JSONObject): DriverAsset = DriverAsset(
            key = o.optString("key"),
            variant = o.optString("variant"),
            slug = o.optString("slug"),
            name = o.optString("name"),
            url = o.optString("url"),
            sha256 = o.optString("expectedSha256"),
            size = o.optLong("size", 0L),
            tag = o.optString("tag"),
            date = o.optString("date"),
            isBundled = o.optBoolean("isBundled", false),
            bundledAssetPath = "",
            description = o.optString("description"),
            family = o.optString("family", "turnip")
        )
    }
}

/** 已安装到 App 私有目录的驱动条目。 */
data class InstalledDriver(
    val key: String,
    val asset: DriverAsset,
    val dirPath: String,             // 驱动所在目录
    val soPath: String,              // 解压并校验后的 libvulkan_driver.so 绝对路径
    val icdJsonPath: String,         // 对应生成的 Vulkan ICD JSON 绝对路径
    val realSha256: String,          // .so 文件真实 SHA-256（熔断器以此为准）
    val metaDriverName: String,      // 来自 zip 内 meta.json 的名称，如 "Mesa Turnip v27..."
    val metaDriverVersion: String,   // 如 "Vulkan 1.4.370"
    val installedAtMs: Long,
    val probeVerified: Boolean,
    val probeDeviceName: String,
    val probeApiVersion: String,
    val probeSummary: String
) {
    fun isCurrentlyActive(context: android.content.Context): Boolean =
        GpuDriverStore.getActiveKey(context) == key
}

/** 设备硬件画像（CPU/SoC、GPU 渲染器、页大小、ABI、推荐驱动变体）。 */
data class GpuDeviceProfile(
    val deviceModel: String,         // Build.MODEL
    val deviceBrand: String,         // Build.BRAND / MANUFACTURER
    val socModel: String,            // Build.SOC_MODEL
    val gpuRenderer: String,         // GLES GL_RENDERER，如 Adreno (TM) 840
    val gpuVendor: String,
    val gpuVersion: String,          // GL_VERSION
    val abis: List<String>,
    val isArm64: Boolean,
    val pageSizeBytes: Long,
    val recommendedVariant: String,  // 空表示不推荐 Turnip
    val recommendReason: String,
    val supportedTurnip: Boolean,    // 是否为 Adreno 6xx/7xx/8xx 且 arm64
    val sysVulkanOk: Boolean,
    val sysVulkanDeviceName: String,
    val sysVulkanApiVersion: String
)
