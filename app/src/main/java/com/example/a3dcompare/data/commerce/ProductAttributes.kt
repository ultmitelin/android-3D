package com.example.a3dcompare.data.commerce

import org.json.JSONObject
import java.util.TreeMap

/**
 * SKU 规格属性的编解码。
 *
 * 存储格式选择 JSON 对象文本而不是自定义分隔符：规格值里可能出现 `|`、`;`、`=` 等
 * 任何分隔符候选，JSON 是唯一不需要不断加转义规则的方案。
 *
 * 编解码必须容错：历史脏数据、平台返回的数组格式等等，解析失败一律退化成空表，
 * 不允许把异常抛到 UI（详情页因为一条脏属性就崩掉是不可接受的）。
 */
object ProductAttributes {

    val EMPTY: Map<String, String> = emptyMap()

    /** 编码为 JSON 文本；键按字典序输出，保证同样的属性产生同样的字符串（便于比对 / 去重）。 */
    fun encode(attributes: Map<String, String>): String {
        if (attributes.isEmpty()) return "{}"
        val json = JSONObject()
        TreeMap(attributes).forEach { (key, value) -> json.put(key, value) }
        return json.toString()
    }

    /** 解码；非法输入（空串、数组、坏 JSON）返回空表。 */
    fun decode(raw: String?): Map<String, String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "{}" || !text.startsWith("{")) {
            return EMPTY
        }
        return try {
            val json = JSONObject(text)
            val result = LinkedHashMap<String, String>()
            json.keys().forEach { key ->
                val value = json.optString(key, "")
                if (key.isNotBlank() && value.isNotBlank()) {
                    result[key] = value
                }
            }
            result
        } catch (error: Exception) {
            EMPTY
        }
    }

    /** 从 `颜色=黑;尺寸=M` 这类用户输入解析（UI 层快捷输入用）。 */
    fun parseUserInput(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return EMPTY
        return raw.split(';', '；', ',', '，')
            .mapNotNull { chunk ->
                val parts = chunk.split('=', ':', '：')
                if (parts.size < 2) return@mapNotNull null
                val key = parts.first().trim()
                val value = parts.drop(1).joinToString("=").trim()
                if (key.isEmpty() || value.isEmpty()) null else key to value
            }
            .toMap()
    }
}
