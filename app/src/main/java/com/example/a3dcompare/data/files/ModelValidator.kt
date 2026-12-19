package com.example.a3dcompare.data.files

import com.example.a3dcompare.data.model.ModelFormat
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 模型文件校验。
 *
 * 目标是在「文件落盘前」就拦掉明显无效的内容，避免把 0 字节文件、被截断的下载、
 * 或者误选的图片塞进模型库，从而在 WebView 里表现为难以排查的加载失败。
 *
 * 该对象只依赖 java.io 与 org.json，可以完全在 JVM 单元测试中运行。
 */
object ModelValidator {

    private const val GLB_MAGIC = 0x46546C67 // "glTF" 小端
    private const val GLB_CHUNK_JSON = 0x4E4F534A // "JSON"
    private const val GLB_CHUNK_BIN = 0x004E4942 // "BIN\0"

    private const val MAX_JSON_SCAN = 4 * 1024 * 1024 // .gltf 只扫描前 4MB，避免超长文件占用内存

    data class Outcome(
        val valid: Boolean,
        val format: ModelFormat?,
        val warning: String? = null,
        val reason: String? = null
    ) {
        companion object {
            fun invalid(reason: String) = Outcome(valid = false, format = null, reason = reason)
        }
    }

    /** 根据扩展名分派到 GLB / GLTF 校验。 */
    fun validate(file: File): Outcome {
        if (!file.exists() || !file.isFile) {
            return Outcome.invalid("文件不存在")
        }
        if (file.length() <= 0L) {
            return Outcome.invalid("文件为空")
        }
        return when (ModelFormat.fromFileName(file.name)) {
            ModelFormat.GLB -> validateGlb(file)
            ModelFormat.GLTF -> validateGltf(file)
            null -> Outcome.invalid("不支持的扩展名，仅支持 .glb / .gltf")
        }
    }

    /** GLB：校验 12 字节头 + 首块必须为 JSON，并检查声明长度与实际长度是否一致。 */
    fun validateGlb(file: File): Outcome {
        val length = file.length()
        if (length < 20L) {
            return Outcome.invalid("GLB 文件过小，不是有效的二进制 glTF")
        }
        val header = ByteArray(12)
        file.inputStream().use { readFully(it, header) }

        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buffer.int
        val version = buffer.int
        val declared = buffer.int

        if (magic != GLB_MAGIC) {
            return Outcome.invalid("GLB 魔数不正确，可能不是 GLB 文件")
        }
        if (version != 2) {
            return Outcome.invalid("不支持的 GLB 版本 $version，仅支持 glTF 2.0")
        }
        if (declared.toLong() != length) {
            // 不直接判死：部分导出器写的长度不可靠，但必须告知用户
            return Outcome(
                valid = true,
                format = ModelFormat.GLB,
                warning = "GLB 头部声明长度($declared)与文件实际大小($length)不一致，模型可能被截断"
            )
        }

        val chunkHeader = ByteArray(8)
        file.inputStream().use { stream ->
            stream.skip(12)
            readFully(stream, chunkHeader)
        }
        val chunk = ByteBuffer.wrap(chunkHeader).order(ByteOrder.LITTLE_ENDIAN)
        val chunkLength = chunk.int
        val chunkType = chunk.int
        if (chunkType != GLB_CHUNK_JSON) {
            return Outcome.invalid("GLB 首个数据块不是 JSON 块，文件结构损坏")
        }
        if (chunkLength <= 0 || chunkLength > length - 20) {
            return Outcome.invalid("GLB JSON 块长度非法，文件可能已损坏")
        }
        return Outcome(valid = true, format = ModelFormat.GLB)
    }

    /**
     * GLTF：确认是 JSON 且含 asset.version。
     * 若 buffers/images 引用了外部文件，给出告警——WebView 无法解析相对路径，
     * 这类模型需要用户导出为单文件 .glb。
     */
    fun validateGltf(file: File): Outcome {
        val text = try {
            file.inputStream().use { stream -> readPrefix(stream, MAX_JSON_SCAN) }
        } catch (error: Exception) {
            return Outcome.invalid("读取 .gltf 失败：${error.message}")
        }

        if (text.isBlank()) {
            return Outcome.invalid(".gltf 内容为空")
        }

        val json = try {
            JSONObject(text)
        } catch (error: Exception) {
            return Outcome.invalid(".gltf 不是合法 JSON：${error.message}")
        }

        val asset = json.optJSONObject("asset")
        if (asset == null || asset.optString("version").isBlank()) {
            return Outcome.invalid(".gltf 缺少 asset.version 字段")
        }

        val external = collectExternalUris(json)
        return if (external.isEmpty()) {
            Outcome(valid = true, format = ModelFormat.GLTF)
        } else {
            Outcome(
                valid = true,
                format = ModelFormat.GLTF,
                warning = "该 .gltf 引用了 ${external.size} 个外部资源（如 .bin/贴图），" +
                    "在应用内可能无法加载，建议改用单文件 .glb"
            )
        }
    }

    /** 统计非内嵌（data: / 空）的外部 URI 数量。 */
    fun collectExternalUris(json: JSONObject): List<String> {
        val result = mutableListOf<String>()
        for (key in arrayOf("buffers", "images")) {
            val array = json.optJSONArray(key) ?: continue
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val uri = item.optString("uri").trim()
                if (uri.isNotEmpty() && !uri.startsWith("data:")) {
                    result += uri
                }
            }
        }
        return result
    }

    /** 用于流式校验（例如下载完成后、尚未落盘时）。 */
    fun validateStream(input: InputStream, format: ModelFormat, totalBytes: Long): Outcome {
        return when (format) {
            ModelFormat.GLB -> {
                val header = ByteArray(12)
                val read = readFully(input, header)
                if (read < 12) {
                    return Outcome.invalid("数据不足 12 字节，不是有效 GLB")
                }
                val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                when {
                    buffer.int != GLB_MAGIC -> Outcome.invalid("GLB 魔数不正确")
                    buffer.int != 2 -> Outcome.invalid("不支持的 GLB 版本")
                    totalBytes > 0 && buffer.int.toLong() != totalBytes ->
                        Outcome(true, ModelFormat.GLB, warning = "GLB 声明长度与实际大小不一致")
                    else -> Outcome(true, ModelFormat.GLB)
                }
            }

            ModelFormat.GLTF -> Outcome(true, ModelFormat.GLTF)
        }
    }

    private fun readFully(input: InputStream, target: ByteArray): Int {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read <= 0) break
            offset += read
        }
        return offset
    }

    private fun readPrefix(input: InputStream, limit: Int): String {
        val buffer = ByteArray(limit)
        var offset = 0
        while (offset < limit) {
            val read = input.read(buffer, offset, limit - offset)
            if (read <= 0) break
            offset += read
        }
        return String(buffer, 0, offset, Charsets.UTF_8)
    }
}
