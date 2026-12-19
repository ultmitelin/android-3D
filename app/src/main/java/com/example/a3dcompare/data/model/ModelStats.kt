package com.example.a3dcompare.data.model

import org.json.JSONArray
import org.json.JSONObject

/** 单张纹理的分辨率；图片尚未解码完成时 [width] / [height] 为 null。 */
data class TextureStats(
    val name: String,
    val width: Int?,
    val height: Int?
) {
    val pixels: Long? get() = if ((width != null) && (height != null)) width.toLong() * height else null

    /** 例如 "map · 2048×2048"；尺寸未知时显示 "map · 尺寸未知"。 */
    val display: String
        get() = if (width != null && height != null) "$name · $width×$height" else "$name · 尺寸未知"
}

/**
 * 世界坐标下的包围盒尺寸。
 *
 * glTF 不强制物理单位，因此这里只是「模型单位」的数值，UI 不能标成 mm / cm。
 */
data class BoundingBoxStats(val x: Double, val y: Double, val z: Double)

/**
 * 模型技术参数（由 Three.js 侧 `model-stats.js` 统计后经桥协议上报）。
 *
 * 设计约定：**凡是无法可靠获取的指标一律为 null**，UI 必须显示「暂不可用」。
 * 用 0 冒充「没统计到」会让用户误判成「这个模型真的没有材质 / 没有纹理」。
 *
 * 另外几个容易混淆的口径在这里固定下来：
 *  · [vertexCount] 是「渲染出来的顶点属性总量」（含 InstancedMesh 的实例倍数），
 *    不等于唯一空间顶点数——后者是 [uniqueVertexCount]（按 geometry 去重）；
 *  · [triangleCount] 只统计三角图元，POINTS / LINES 计为 0 并分别归到
 *    [pointCount] / [lineCount]，不会被混算成面数；
 *  · [drawCalls] 由 geometry.groups 推导，可能因视锥剔除而偏大，
 *    因此 [drawCallsExact] 为 false 时 UI 必须显示为「≈ N」。
 */
data class ModelStats(
    /**
     * 是否真的分析到了场景。
     *
     * false 表示「引擎侧根本没拿到可遍历的对象」，与「分析成功但这个模型确实没有材质」
     * 是两件事：前者 UI 要说「引擎未提供参数」，后者可以正常显示 0。
     */
    val available: Boolean = true,
    // A. 几何
    val vertexCount: Long? = null,
    val uniqueVertexCount: Long? = null,
    val triangleCount: Long? = null,
    // B. 场景
    val meshCount: Int? = null,
    val nodeCount: Int? = null,
    // C. 材质
    val materialCount: Int? = null,
    val textureCount: Int? = null,
    // D. 资源
    val fileSizeBytes: Long? = null,
    val textures: List<TextureStats> = emptyList(),
    val textureTotalPixels: Long? = null,
    val boundingBox: BoundingBoxStats? = null,
    val surfaceArea: Double? = null,
    val drawCalls: Int? = null,
    val drawCallsExact: Boolean = false,
    // 扩展
    val hasAnimation: Boolean = false,
    val animationCount: Int = 0,
    val hasSkeleton: Boolean = false,
    val skinnedMeshCount: Int? = null,
    val instancedMeshCount: Int? = null,
    val instanceCount: Long? = null,
    val pointCount: Int? = null,
    val lineCount: Int? = null,
    /** 仍有多少张纹理尺寸未知（图片未解码完成）；>0 表示数据可能稍后刷新。 */
    val texturePending: Int = 0,
    /** 表面积等重指标因预算不足被跳过。 */
    val truncated: Boolean = false
) {
    /** 主贴图（像素最多的一张），UI 摘要用。 */
    val largestTexture: TextureStats?
        get() = textures.maxByOrNull { it.pixels ?: 0L }?.takeIf { it.pixels != null }

    companion object {

        /**
         * 从桥协议 JSON 解析。
         *
         * 全程容错：字段缺失 / 类型不对 / 嵌套结构异常都不会抛异常，
         * 解析失败的那一项变成 null（= 暂不可用），其余字段照常可用。
         */
        fun fromJson(json: JSONObject): ModelStats {
            val textures = json.optJSONArray("textures")?.let(::parseTextures) ?: emptyList()
            return ModelStats(
                // 字段缺失时默认 true：兼容没有任何 available 标记的旧载荷
                available = json.optBoolean("available", true),
                vertexCount = json.longOrNull("vertexCount"),
                uniqueVertexCount = json.longOrNull("uniqueVertexCount"),
                triangleCount = json.longOrNull("triangleCount"),
                meshCount = json.intOrNull("meshCount"),
                nodeCount = json.intOrNull("nodeCount"),
                materialCount = json.intOrNull("materialCount"),
                textureCount = json.intOrNull("textureCount"),
                fileSizeBytes = json.longOrNull("fileSizeBytes"),
                textures = textures,
                textureTotalPixels = json.longOrNull("textureTotalPixels"),
                boundingBox = parseBoundingBox(json.optJSONObject("boundingBox")),
                surfaceArea = json.doubleOrNull("surfaceArea"),
                drawCalls = json.intOrNull("drawCalls"),
                drawCallsExact = json.optBoolean("drawCallsExact", false),
                hasAnimation = json.optBoolean("hasAnimation", false),
                animationCount = json.optInt("animationCount", 0),
                hasSkeleton = json.optBoolean("hasSkeleton", false),
                skinnedMeshCount = json.intOrNull("skinnedMeshCount"),
                instancedMeshCount = json.intOrNull("instancedMeshCount"),
                instanceCount = json.longOrNull("instanceCount"),
                pointCount = json.intOrNull("pointCount"),
                lineCount = json.intOrNull("lineCount"),
                texturePending = json.optInt("texturePending", 0),
                truncated = json.optBoolean("truncated", false)
            )
        }

        private fun parseTextures(array: JSONArray): List<TextureStats> {
            val list = ArrayList<TextureStats>(array.length())
            for (index in 0 until array.length()) {
                val entry = array.optJSONObject(index) ?: continue
                list += TextureStats(
                    name = entry.optString("name").ifBlank { "texture" },
                    width = entry.intOrNull("width"),
                    height = entry.intOrNull("height")
                )
            }
            return list
        }

        private fun parseBoundingBox(json: JSONObject?): BoundingBoxStats? {
            if (json == null) {
                return null
            }
            val x = json.doubleOrNull("x") ?: return null
            val y = json.doubleOrNull("y") ?: return null
            val z = json.doubleOrNull("z") ?: return null
            return BoundingBoxStats(x = x, y = y, z = z)
        }
    }
}

/* ------------------------------------------------------------------ */
/* JSON 读取辅助：区分「字段缺失 / 为 null」与「值为 0」                */
/* ------------------------------------------------------------------ */

private fun JSONObject.longOrNull(key: String): Long? =
    if (has(key) && !isNull(key)) optLong(key) else null

private fun JSONObject.intOrNull(key: String): Int? =
    if (has(key) && !isNull(key)) optInt(key) else null

private fun JSONObject.doubleOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) {
        return null
    }
    val value = optDouble(key, Double.NaN)
    return if (value.isFinite()) value else null
}
