package com.example.a3dcompare.data.model

/** 支持的模型格式与对应的 MIME（WebViewAssetLoader 会用它回写 Content-Type）。 */
enum class ModelFormat(val extension: String, val mimeType: String) {
    GLB("glb", "model/gltf-binary"),
    GLTF("gltf", "model/gltf+json");

    companion object {
        fun fromExtension(extension: String?): ModelFormat? =
            entries.firstOrNull { it.extension.equals(extension, ignoreCase = true) }

        fun fromFileName(fileName: String): ModelFormat? =
            fromExtension(fileName.substringAfterLast('.', ""))
    }
}

/** 模型来源，决定 UI 徽标与可用的后续操作。 */
enum class ModelSource(val label: String) {
    IMPORT("本地导入"),
    DEMO("示例模型"),
    /** 随 APK 发布的内置真实模型（首次启动时播种）。 */
    BUNDLED("内置模型"),
    SHOWCASE("在线示例"),
    AI("AI 生成");

    companion object {
        fun fromName(value: String?): ModelSource =
            entries.firstOrNull { it.name == value } ?: IMPORT
    }
}

/**
 * 领域模型：UI / ViewModel 只依赖它，不直接接触 Room 实体。
 *
 * [storedFileName] 恒为 ASCII（UUID + 扩展名），真正的用户文件名保存在 [displayName]，
 * 这样磁盘路径与 URL 永远不会出现中文、空格或 '+' 等需要转义的字符。
 */
data class ModelRecord(
    val id: String,
    val displayName: String,
    val storedFileName: String,
    val format: ModelFormat,
    val sizeBytes: Long,
    val source: ModelSource,
    val category: String,
    val tags: List<String>,
    val createdAt: Long,
    val updatedAt: Long,
    val lastOpenedAt: Long?,
    val originUrl: String?,
    val note: String?,
    val favorite: Boolean,
    val importWarning: String?,
    /**
     * 引擎渲染用的朝向修正值，已规范化（形如 `0deg 0deg 90deg`）；null 表示不旋转。
     *
     * 来源：原始网页引擎 PRESET 中每个模型自带的朝向（例如 Tripo 生成结果需要 +90° 偏航）。
     */
    val orientation: String? = null
) {
    val isDemo: Boolean get() = source == ModelSource.DEMO

    /** 是否有真正的朝向修正（非零旋转）。 */
    val hasOrientation: Boolean get() = orientation != null
}
