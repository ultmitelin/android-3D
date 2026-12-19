package com.example.a3dcompare.data.commerce.catalog

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * 单位换算（纯函数）。
 *
 * 精度策略：
 *  · 换算用 BigDecimal（DECIMAL64），避免 0.21 * 1000 = 210.00000000000003 这类浮点噪声；
 *  · 展示时统一保留最多 3 位小数并去掉尾随零，因此 `0.21 kg -> 210 g`、`8 mm -> 0.8 cm` 都是干净输出；
 *  · 量纲不同或单位不受支持时返回 null —— **绝不猜测**（例如把「斤」当「克」）。
 */
object AttributeUnits {

    private val MATH = MathContext.DECIMAL64
    private const val DISPLAY_SCALE = 3

    /** 换算到 [to]；无法换算返回 null。 */
    fun convert(value: Double, from: AttributeUnit, to: AttributeUnit): Double? {
        if (!from.isMeasurable || !to.isMeasurable) {
            return null
        }
        if (from.dimension != to.dimension) {
            return null
        }
        if (from == to) {
            return value
        }
        val inBase = BigDecimal.valueOf(value).multiply(BigDecimal.valueOf(from.factorToBase), MATH)
        return inBase.divide(BigDecimal.valueOf(to.factorToBase), MATH).toDouble()
    }

    /** 「数值 + 单位」的展示文本；无单位时只输出数值。 */
    fun format(value: Double, unit: AttributeUnit): String {
        val text = BigDecimal.valueOf(value)
            .setScale(DISPLAY_SCALE, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
        return if (unit.symbol.isEmpty()) text else "$text ${unit.symbol}"
    }
}

/**
 * 标准化后的「可比较值」。
 *
 * 只保留**与比较有关**的语义：数值对齐到标准单位、文本折叠大小写、枚举落到规范 ID。
 * 原始文本始终由 [NormalizedAttributeValue.rawText] 保留，用于展示与追溯。
 */
sealed interface ComparableValue {

    data class Number(val value: Double, val unit: AttributeUnit) : ComparableValue

    data class Text(val value: String) : ComparableValue

    data class Flag(val value: Boolean) : ComparableValue

    data class Choice(val id: String, val label: String) : ComparableValue

    /** 与另一个可比较值是否「相等」。类型不同一律视为不等。 */
    fun sameAs(other: ComparableValue): Boolean = when (this) {
        is Number ->
            other is Number && other.unit == unit && kotlin.math.abs(other.value - value) < EPSILON

        is Text -> other is Text && other.value == value
        is Flag -> other is Flag && other.value == value
        is Choice -> other is Choice && other.id == id
    }

    companion object {
        /** 抵消换算产生的浮点噪声（远小于任何真实业务差异）。 */
        private const val EPSILON = 1e-6
    }
}

/**
 * 一个原始取值的标准化结果。
 *
 * [standardized] 为 false 时 [comparable] 一定为 null，UI 需要打「未标准化」标记，
 * 但**仍然照常展示** [display]（原始文本）——不能因为换算不了就把数据藏起来。
 */
data class NormalizedAttributeValue(
    val rawText: String,
    val display: String,
    val comparable: ComparableValue?,
    val standardized: Boolean,
    val reason: String? = null
) {
    val isEmpty: Boolean get() = rawText.isBlank()

    companion object {
        fun unstandardized(raw: String, reason: String): NormalizedAttributeValue =
            NormalizedAttributeValue(
                rawText = raw,
                display = raw,
                comparable = null,
                standardized = false,
                reason = reason
            )
    }
}

/**
 * 原始文本 -> 标准化值（纯函数，全部业务规则的落点）。
 *
 * 规则：
 *  · NUMBER：解析「数值 + 可选单位」；单位缺省时按该参数的标准单位理解；
 *    不在允许清单里的单位**不换算**，标记未标准化；
 *  · BOOLEAN：中英文常见写法都能识别；
 *  · ENUM：只认该参数声明的选项别名，认不出就标记未标准化（不落到第一个选项）；
 *  · TEXT：折叠大小写后直接比较，保留原始文本用于展示。
 */
object AttributeNormalizer {

    /**
     * 数值 + 单位。刻意只接受「一个数 + 一段字母/中文单位」，不做自然语言解析：
     * 「约 210 克（单只）」这种应让用户在编辑页填写规范值，而不是靠正则猜。
     */
    private val NUMBER_PATTERN =
        Regex("""^([+-]?\d+(?:[.,]\d+)?)\s*([A-Za-z\u4e00-\u9fa5]*)$""")

    private val TRUE_WORDS = setOf("是", "有", "支持", "含", "真", "true", "yes", "y", "1")
    private val FALSE_WORDS = setOf("否", "无", "不支持", "不含", "假", "false", "no", "n", "0")

    fun normalize(definition: AttributeDefinition, rawText: String): NormalizedAttributeValue {
        val raw = rawText.trim()
        if (raw.isEmpty()) {
            return NormalizedAttributeValue.unstandardized("", "空值")
        }
        return when (definition.valueType) {
            AttributeValueType.TEXT -> NormalizedAttributeValue(
                rawText = raw,
                display = raw,
                comparable = ComparableValue.Text(raw.lowercase()),
                standardized = true
            )

            AttributeValueType.BOOLEAN -> normalizeBoolean(raw)
            AttributeValueType.ENUM -> normalizeEnum(definition, raw)
            AttributeValueType.NUMBER -> normalizeNumber(definition, raw)
        }
    }

    private fun normalizeBoolean(raw: String): NormalizedAttributeValue {
        val key = raw.lowercase()
        val flag = when {
            key in TRUE_WORDS -> true
            key in FALSE_WORDS -> false
            else -> null
        } ?: return NormalizedAttributeValue.unstandardized(raw, "无法识别为「是/否」")

        return NormalizedAttributeValue(
            rawText = raw,
            display = if (flag) "是" else "否",
            comparable = ComparableValue.Flag(flag),
            standardized = true
        )
    }

    private fun normalizeEnum(
        definition: AttributeDefinition,
        raw: String
    ): NormalizedAttributeValue {
        val key = AttributeNames.normalize(raw)
        val matched = definition.options.firstOrNull { option ->
            AttributeNames.normalize(option.id) == key ||
                AttributeNames.normalize(option.label) == key ||
                option.aliases.any { AttributeNames.normalize(it) == key }
        } ?: return NormalizedAttributeValue.unstandardized(
            raw,
            "不是「${definition.label}」的已知取值" +
                "（${definition.options.joinToString("/") { it.label }}）"
        )

        return NormalizedAttributeValue(
            rawText = raw,
            display = matched.label,
            comparable = ComparableValue.Choice(matched.id, matched.label),
            standardized = true
        )
    }

    private fun normalizeNumber(
        definition: AttributeDefinition,
        raw: String
    ): NormalizedAttributeValue {
        val match = NUMBER_PATTERN.matchEntire(raw)
            ?: return NormalizedAttributeValue.unstandardized(raw, "无法识别为数值")

        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull()
            ?: return NormalizedAttributeValue.unstandardized(raw, "无法识别为数值")
        val unitText = match.groupValues[2]

        // 无单位：只有该参数本身带标准单位时才按标准单位理解（否则是纯数字）
        val sourceUnit = if (unitText.isEmpty()) {
            definition.standardUnit
        } else {
            AttributeUnit.fromSymbol(unitText)
                ?: return NormalizedAttributeValue.unstandardized(raw, "不支持的单位「$unitText」")
        }

        if (!definition.hasUnits) {
            // 定义了纯数字参数却带了单位 -> 不猜，原样保留
            return if (unitText.isEmpty()) {
                NormalizedAttributeValue(
                    rawText = raw,
                    display = AttributeUnits.format(value, AttributeUnit.NONE),
                    comparable = ComparableValue.Number(value, AttributeUnit.NONE),
                    standardized = true
                )
            } else {
                NormalizedAttributeValue.unstandardized(raw, "该参数不接受单位")
            }
        }

        val accepted = definition.allAcceptedUnits
        if (sourceUnit !in accepted) {
            return NormalizedAttributeValue.unstandardized(
                raw,
                "不支持从 ${sourceUnit.symbol} 换算" +
                    "（可用：${accepted.joinToString("/") { it.symbol }}）"
            )
        }

        val converted = AttributeUnits.convert(value, sourceUnit, definition.standardUnit)
            ?: return NormalizedAttributeValue.unstandardized(
                raw,
                "无法从 ${sourceUnit.symbol} 换算到 ${definition.standardUnit.symbol}"
            )

        return NormalizedAttributeValue(
            rawText = raw,
            display = AttributeUnits.format(converted, definition.standardUnit),
            comparable = ComparableValue.Number(converted, definition.standardUnit),
            standardized = true
        )
    }
}
