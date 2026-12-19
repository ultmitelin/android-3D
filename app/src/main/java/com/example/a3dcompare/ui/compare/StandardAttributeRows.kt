package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.data.commerce.catalog.AttributeDefinition
import com.example.a3dcompare.data.commerce.catalog.CategoryDefinition
import com.example.a3dcompare.data.commerce.catalog.CategoryRegistry
import com.example.a3dcompare.data.commerce.catalog.StandardAttributeMapper
import com.example.a3dcompare.data.commerce.catalog.StandardFieldSet
import com.example.a3dcompare.data.commerce.catalog.StandardFieldValue

/**
 * 标准参数对照行的构建结果。
 *
 * [consumedRawNames] 是被标准参数「吞吐」掉的原始字段名：这些字段已经在标准行里
 * 出现过，不能再作为原始行重复展示，否则同一个值会出现两遍。
 */
internal data class StandardRowPlan(
    val rows: List<ProductRow> = emptyList(),
    val consumedRawNames: Set<String> = emptySet()
)

/**
 * 决定两个商品用哪套标准参数比较（纯函数）。
 *
 * 规则：
 *  · 两边类别相同 → 用它；
 *  · 只有一边有类别 → 用它（另一边的原始属性如果命中别名也能对齐，这才是标准化的意义）；
 *  · 两边类别不同 → **不做标准对齐**，退回纯原始字段比较。
 *    把跑鞋的 `weight` 和手机的 `weight` 强行对齐会得出错误结论，宁可不比。
 */
internal fun compareCategory(
    a: CompareProductContext?,
    b: CompareProductContext?
): CategoryDefinition? {
    val aCategory = CategoryRegistry.category(a?.categoryId)
    val bCategory = CategoryRegistry.category(b?.categoryId)
    return when {
        aCategory != null && bCategory != null && aCategory.id != bCategory.id -> null
        else -> aCategory ?: bCategory
    }
}

/**
 * 构建标准参数行（纯函数）。
 *
 * 行顺序完全由 Schema 的 `displayOrder` 决定，与商品里字段出现的先后无关 ——
 * 这样两个商品的表格行位置永远一致，肉眼扫读才有意义。
 */
internal fun buildStandardRows(
    a: CompareProductContext?,
    b: CompareProductContext?
): StandardRowPlan {
    val category = compareCategory(a, b) ?: return StandardRowPlan()

    val aFields = StandardAttributeMapper.resolve(
        category = category,
        rawAttributes = a?.attributes.orEmpty(),
        explicitParameters = a?.standardParameters.orEmpty()
    )
    val bFields = StandardAttributeMapper.resolve(
        category = category,
        rawAttributes = b?.attributes.orEmpty(),
        explicitParameters = b?.standardParameters.orEmpty()
    )

    val rows = mutableListOf<ProductRow>()
    category.orderedAttributes.forEach { definition ->
        val aValue = aFields.field(definition.id)
        val bValue = bFields.field(definition.id)
        // 两边都没有这项 -> 不出行，避免整张表被 9 行「暂无数据」淹没
        if (aValue == null && bValue == null) {
            return@forEach
        }
        rows += ProductRow(
            label = definition.label,
            a = aValue?.display.orEmpty(),
            b = bValue?.display.orEmpty(),
            differs = !sameStandardValue(aValue, bValue),
            standard = true,
            note = buildNote(definition, aFields, bFields, aValue, bValue)
        )
    }

    val consumed = buildSet {
        a?.attributes?.keys?.forEach { if (category.resolve(it) != null) add(it) }
        b?.attributes?.keys?.forEach { if (category.resolve(it) != null) add(it) }
    }

    return StandardRowPlan(rows = rows, consumedRawNames = consumed)
}

/** 两侧标准化值是否相同；缺一侧即视为不同（渲染成「暂无数据」+ 差异标记）。 */
private fun sameStandardValue(a: StandardFieldValue?, b: StandardFieldValue?): Boolean = when {
    a == null && b == null -> true
    a == null || b == null -> false
    else -> StandardAttributeMapper.sameValue(a.value, b.value)
}

/**
 * 行注释：把「追溯信息 / 未标准化原因 / 映射冲突」合成为一句话。
 *
 * 这三类信息都不能省：
 *  · 追溯：用户要知道「Midsole」被当成了「中底材料」；
 *  · 未标准化：`1 斤` 换算不了，得告诉用户为什么；
 *  · 冲突：两个原始字段指向同一标准参数且取值不同，绝不静默取一个。
 */
private fun buildNote(
    definition: AttributeDefinition,
    aFields: StandardFieldSet,
    bFields: StandardFieldSet,
    aValue: StandardFieldValue?,
    bValue: StandardFieldValue?
): String? {
    val parts = mutableListOf<String>()

    val aSource = aValue?.sourceName
    val bSource = bValue?.sourceName
    val sources = listOfNotNull(aSource, bSource).distinct()
        .filter { it != definition.label }
    if (sources.isNotEmpty()) {
        parts += "原始字段：${sources.joinToString(" / ")}"
    }

    listOf(aValue, bValue).forEach { value ->
        if (value != null && !value.standardized) {
            value.value.reason?.let { reason ->
                parts += "「${value.value.rawText}」未标准化：$reason"
            }
        }
    }

    listOf(aFields, bFields).forEach { fields ->
        fields.conflicts[definition.id]?.let { conflict -> parts += conflict.message }
    }

    return parts.distinct().takeIf { it.isNotEmpty() }?.joinToString("；")
}
