package com.example.a3dcompare.data.commerce.catalog

/**
 * 一个标准字段的最终取值。
 *
 * [sourceName] 是它的来源原始字段名（用户在编辑页直接填写标准参数时为 null）。
 * 保留它是硬性要求：**映射结果必须能追溯回原始名称和值**，否则一旦映射错了
 * 用户无法判断是数据问题还是系统问题。
 */
data class StandardFieldValue(
    val parameterId: String,
    val definition: AttributeDefinition,
    val value: NormalizedAttributeValue,
    val sourceName: String? = null
) {
    val display: String get() = value.display
    val standardized: Boolean get() = value.standardized
}

/**
 * 映射冲突：同一商品的多个原始字段指向同一个标准参数，且取值不一致。
 *
 * 处理方式：**不静默覆盖**。第一个出现的值作为展示值，其余值列进 [sources]，
 * 并在比较页给出明确提示，让用户自己去整理原始数据。
 */
data class AttributeConflict(
    val parameterId: String,
    val label: String,
    /** 原始字段名 -> 原始取值（含被采用的那条）。 */
    val sources: List<Pair<String, String>>
) {
    val message: String
        get() = "多个原始字段指向「$label」且取值不一致：" +
            sources.joinToString("；") { (name, value) -> "$name=$value" }
}

/**
 * 一个商品在某个类别下的标准化结果。
 *
 * [unmatched] 是「没能映射到任何标准参数」的原始字段，必须原样保留并继续展示。
 */
data class StandardFieldSet(
    val category: CategoryDefinition,
    val fields: Map<String, StandardFieldValue> = emptyMap(),
    val conflicts: Map<String, AttributeConflict> = emptyMap(),
    val unmatched: Map<String, String> = emptyMap()
) {
    val isEmpty: Boolean get() = fields.isEmpty() && unmatched.isEmpty()

    fun field(parameterId: String): StandardFieldValue? = fields[parameterId]
}

/**
 * 原始属性 -> 标准参数（纯函数）。
 *
 * 取值优先级：
 *  1. 用户在编辑页**直接填写**的标准参数（`explicitParameters`，parameterId -> 原始文本）；
 *  2. 原始字段名经别名表精确映射得到的值（`rawAttributes`）。
 *
 * 冲突规则见 [AttributeConflict]。任何情况下都不会修改传入的原始属性表本身。
 */
object StandardAttributeMapper {

    fun resolve(
        category: CategoryDefinition,
        rawAttributes: Map<String, String> = emptyMap(),
        explicitParameters: Map<String, String> = emptyMap()
    ): StandardFieldSet {
        val fields = LinkedHashMap<String, StandardFieldValue>()
        val conflicts = LinkedHashMap<String, AttributeConflict>()
        val unmatched = LinkedHashMap<String, String>()

        // 1) 显式填写的标准参数（最高优先级）
        explicitParameters.forEach { (parameterId, rawValue) ->
            val definition = category.attribute(parameterId) ?: return@forEach
            val text = rawValue.trim()
            if (text.isEmpty()) {
                return@forEach
            }
            fields[parameterId] = StandardFieldValue(
                parameterId = parameterId,
                definition = definition,
                value = AttributeNormalizer.normalize(definition, text),
                sourceName = null
            )
        }

        // 2) 原始字段名映射
        rawAttributes.forEach { (name, value) ->
            val definition = category.resolve(name)
            if (definition == null) {
                unmatched[name] = value
                return@forEach
            }
            val text = value.trim()
            if (text.isEmpty()) {
                return@forEach
            }
            val normalized = AttributeNormalizer.normalize(definition, text)
            val existing = fields[definition.id]

            when {
                existing == null -> {
                    fields[definition.id] = StandardFieldValue(
                        parameterId = definition.id,
                        definition = definition,
                        value = normalized,
                        sourceName = name
                    )
                }

                // 与已有值一致：不是冲突（只是同一件事写了两次），无需提示
                sameValue(existing.value, normalized) -> Unit

                // 取值不一致：保留第一个，记录冲突，绝不覆盖
                else -> {
                    val sources = conflicts[definition.id]?.sources
                        ?: listOfNotNull(
                            existing.sourceName?.let { it to existing.value.rawText }
                        ).ifEmpty { listOf("标准参数" to existing.value.rawText) }
                    conflicts[definition.id] = AttributeConflict(
                        parameterId = definition.id,
                        label = definition.label,
                        sources = sources + (name to text)
                    )
                }
            }
        }

        return StandardFieldSet(
            category = category,
            fields = fields,
            conflicts = conflicts,
            unmatched = unmatched
        )
    }

    /** 两个标准化值是否相等；任一侧未标准化时退回展示文本比较。 */
    fun sameValue(a: NormalizedAttributeValue, b: NormalizedAttributeValue): Boolean {
        val left = a.comparable
        val right = b.comparable
        return if (left != null && right != null) {
            left.sameAs(right)
        } else {
            a.display.equals(b.display, ignoreCase = true)
        }
    }
}
