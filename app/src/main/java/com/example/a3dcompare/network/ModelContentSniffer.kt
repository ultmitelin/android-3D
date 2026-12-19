package com.example.a3dcompare.network

import com.example.a3dcompare.data.model.ModelFormat

/**
 * 下载内容的「字节级」嗅探。
 *
 * 为什么必须有这一层：在线下载失败最常见的原因**不是**网络断，而是地址写错后
 * 服务端返回了一个 200 的 HTML 404 页面（GitHub Pages、CDN、对象存储都会这样），
 * 或者返回一段 JSON 错误体。此时如果只按 HTTP 状态码判断就会当成成功，
 * 然后在模型校验阶段报出「GLB 魔数不正确」，用户完全无法据此定位问题。
 *
 * 这里只依赖纯字节，可在 JVM 单测中覆盖，不涉及 Android API。
 */
object ModelContentSniffer {

    /** `glTF` 的小端整数表示，与 GLB 容器头前 4 字节一致。 */
    private const val GLB_MAGIC = 0x46546C67

    /** 探测所需的最少字节数（GLB 头 12 字节）。 */
    const val PROBE_SIZE = 512

    data class Verdict(
        /** 识别出的格式；null 表示不是可识别的模型内容。 */
        val format: ModelFormat?,
        /** 内容看起来是网页（以 `<` 开头），通常意味着地址错误或返回了错误页。 */
        val looksLikeHtml: Boolean,
        /** 内容看起来是 JSON（可能是 .gltf，也可能是错误体）。 */
        val looksLikeJson: Boolean
    ) {
        val isModel: Boolean get() = format != null
    }

    /**
     * 检查内容前缀。
     *
     * @param prefix 已读取的字节
     * @param length 实际有效长度（可能小于 [prefix] 的容量）
     */
    fun inspect(prefix: ByteArray, length: Int = prefix.size): Verdict {
        val available = minOf(length, prefix.size)
        if (available <= 0) {
            return Verdict(format = null, looksLikeHtml = false, looksLikeJson = false)
        }

        var start = 0
        // 跳过 UTF-8 BOM
        if (available >= 3 &&
            prefix[0] == 0xEF.toByte() &&
            prefix[1] == 0xBB.toByte() &&
            prefix[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        // 跳过前导空白（部分服务端会在 JSON 前加换行）
        while (start < available && prefix[start].isAsciiWhitespace()) {
            start++
        }
        if (start >= available) {
            return Verdict(format = null, looksLikeHtml = false, looksLikeJson = false)
        }

        when (prefix[start].toInt().toChar()) {
            '<' -> return Verdict(format = null, looksLikeHtml = true, looksLikeJson = false)
            // JSON 开头视为 glTF 候选：合法的 .gltf 就是以 '{' 开头的。
            // 不能因为「可能是 JSON 错误体」就拒绝，否则会误杀真模型；
            // 真正的结构校验交给 ModelValidator（会检查 asset.version）。
            '{' -> return Verdict(
                format = ModelFormat.GLTF,
                looksLikeHtml = false,
                looksLikeJson = true
            )
        }

        if (available - start >= 12) {
            val magic = (prefix[start].toInt() and 0xFF) or
                ((prefix[start + 1].toInt() and 0xFF) shl 8) or
                ((prefix[start + 2].toInt() and 0xFF) shl 16) or
                ((prefix[start + 3].toInt() and 0xFF) shl 24)
            if (magic == GLB_MAGIC) {
                return Verdict(format = ModelFormat.GLB, looksLikeHtml = false, looksLikeJson = false)
            }
        }

        return Verdict(format = null, looksLikeHtml = false, looksLikeJson = false)
    }

    /** 从文件名判断扩展名；只认 glb / gltf。 */
    fun extensionOf(fileName: String?): String? {
        val name = fileName?.trim().orEmpty()
        if (name.isEmpty()) {
            return null
        }
        return when (name.substringAfterLast('.', "").lowercase()) {
            "glb" -> "glb"
            "gltf" -> "gltf"
            else -> null
        }
    }

    private fun Byte.isAsciiWhitespace(): Boolean = when (toInt()) {
        0x20, 0x09, 0x0A, 0x0D -> true
        else -> false
    }
}
