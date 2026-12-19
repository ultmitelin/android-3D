package com.example.a3dcompare.data.showcase

import com.example.a3dcompare.data.model.ModelOrientation
import org.json.JSONObject

/**
 * 在线示例目录的解析器。
 *
 * 单独抽出来的原因：
 *  · 它是纯函数（字符串 -> 列表），不依赖 Context / 网络，可以直接在 JVM 单元测试里覆盖；
 *  · 目录是「外部输入」（随 APK 打包但可能被编辑、也可能来自后端），
 *    因此每一行都必须容错：缺 id / 缺 path 的条目直接跳过，而不是让整个目录解析失败。
 *
 * 每条目的 orientation 会经过 [ModelOrientation.sanitize] 归一化，
 * 这样第三方模型（如 Tripo）需要的 +90° 偏航修正可以随目录一起下发。
 */
object ShowcaseCatalogParser {

    fun parse(raw: String): List<ShowcaseItem> {
        val root = try {
            JSONObject(raw)
        } catch (error: Exception) {
            return emptyList()
        }
        val array = root.optJSONArray("items") ?: return emptyList()

        val items = ArrayList<ShowcaseItem>(array.length())
        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val id = json.optString("id").trim()
            val path = json.optString("path").trim()
            if (id.isEmpty() || path.isEmpty()) {
                continue
            }
            items += ShowcaseItem(
                id = id,
                title = json.optString("title").trim().ifBlank { id },
                category = json.optString("category").trim().ifBlank { "在线示例" },
                path = path,
                description = json.optString("description").trim(),
                approxSizeMb = json.optInt("approxSizeMb", 0),
                orientation = ModelOrientation.sanitize(json.optString("orientation"))
            )
        }
        return items
    }
}
