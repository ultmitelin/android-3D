package com.example.a3dcompare.data.commerce.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 参数标准化 / 单位换算的纯函数测试。
 *
 * 这些规则是整个标准化系统的基础：比较页对不对，完全取决于这里的解析与换算。
 * 因此每条规则都单独断言，而不是混在 UI 测试里。
 */
class AttributeNormalizerTest {

    private val schema = CategoryRegistry.runningShoes

    private fun definition(id: String): AttributeDefinition =
        schema.attribute(id) ?: error("Schema 缺少参数 $id")

    /* ---------------------------- 别名匹配 ---------------------------- */

    @Test
    fun `chinese and english aliases map to the same standard parameter`() {
        assertEquals("midsole_material", schema.resolve("中底材料")?.id)
        assertEquals("midsole_material", schema.resolve("Midsole")?.id)
        assertEquals("midsole_material", schema.resolve("中底科技")?.id)
        assertEquals("midsole_material", schema.resolve("Midsole Material")?.id)

        assertEquals("weight", schema.resolve("单只重量")?.id)
        assertEquals("weight", schema.resolve("重量")?.id)
        assertEquals("weight", schema.resolve("Weight")?.id)

        assertEquals("heel_drop", schema.resolve("鞋跟落差")?.id)
        assertEquals("heel_drop", schema.resolve("Drop")?.id)
    }

    @Test
    fun `case and surrounding whitespace are ignored`() {
        assertEquals("weight", schema.resolve("  WEIGHT  ")?.id)
        assertEquals("weight", schema.resolve("weight")?.id)
        assertEquals("midsole_material", schema.resolve("中底 材料")?.id)
        assertEquals("midsole_material", schema.resolve("midsole_material")?.id)
        assertEquals("midsole_material", schema.resolve("Midsole-Material")?.id)
    }

    @Test
    fun `unknown attribute names are not mapped`() {
        assertNull(schema.resolve("配色"))
        assertNull(schema.resolve(""))
        assertNull(schema.resolve("   "))
        // 不允许模糊匹配：包含关系不算命中
        assertNull(schema.resolve("中底材料颜色"))
        assertNull(schema.resolve("Wei"))
    }

    /* ------------------------------ 数值 ------------------------------ */

    @Test
    fun `kilogram is converted to the standard gram unit`() {
        val value = AttributeNormalizer.normalize(definition("weight"), "0.21 kg")

        assertTrue(value.standardized)
        assertEquals("210 g", value.display)
        assertEquals("0.21 kg", value.rawText)
        val number = value.comparable as ComparableValue.Number
        assertEquals(210.0, number.value, 1e-9)
        assertEquals(AttributeUnit.GRAM, number.unit)
    }

    @Test
    fun `bare number uses the standard unit of the parameter`() {
        val value = AttributeNormalizer.normalize(definition("weight"), "210")

        assertTrue(value.standardized)
        assertEquals("210 g", value.display)
    }

    @Test
    fun `gram stays gram and keeps precision`() {
        val value = AttributeNormalizer.normalize(definition("weight"), "198.5g")

        assertTrue(value.standardized)
        assertEquals("198.5 g", value.display)
        assertEquals(198.5, (value.comparable as ComparableValue.Number).value, 1e-9)
    }

    @Test
    fun `centimeter is converted to the standard millimeter unit`() {
        val value = AttributeNormalizer.normalize(definition("heel_drop"), "0.8 cm")

        assertTrue(value.standardized)
        assertEquals("8 mm", value.display)
        assertEquals(8.0, (value.comparable as ComparableValue.Number).value, 1e-9)
    }

    @Test
    fun `millimeter is converted to centimeter when the parameter standard is centimeter`() {
        val centimeterParameter = AttributeDefinition(
            id = "height_cm",
            label = "高度",
            englishName = "Height",
            valueType = AttributeValueType.NUMBER,
            standardUnit = AttributeUnit.CENTIMETER,
            acceptedUnits = listOf(AttributeUnit.MILLIMETER),
            compareMode = AttributeCompareMode.NUMERIC
        )

        val value = AttributeNormalizer.normalize(centimeterParameter, "8 mm")

        assertTrue(value.standardized)
        assertEquals("0.8 cm", value.display)
    }

    @Test
    fun `unsupported units are never converted`() {
        val jin = AttributeNormalizer.normalize(definition("weight"), "0.4 斤")
        assertFalse(jin.standardized)
        assertNull(jin.comparable)
        assertEquals("0.4 斤", jin.display)
        assertNotNull(jin.reason)

        val pound = AttributeNormalizer.normalize(definition("weight"), "0.5 lb")
        assertFalse(pound.standardized)
        assertTrue(pound.reason!!.contains("不支持的单位"))

        // 量纲不对（把毫米当克）同样不换算
        val wrongDimension = AttributeNormalizer.normalize(definition("weight"), "8 mm")
        assertFalse(wrongDimension.standardized)
    }

    @Test
    fun `unparsable numbers are unstandardized but keep the original text`() {
        val value = AttributeNormalizer.normalize(definition("weight"), "约 210 克")

        assertFalse(value.standardized)
        assertEquals("约 210 克", value.display)
        assertEquals("约 210 克", value.rawText)
    }

    /* ---------------------------- 文本 / 布尔 --------------------------- */

    @Test
    fun `text values keep the original casing but compare case insensitively`() {
        val upper = AttributeNormalizer.normalize(definition("midsole_material"), "PEBA")
        val lower = AttributeNormalizer.normalize(definition("midsole_material"), "peba")

        assertTrue(upper.standardized)
        assertEquals("PEBA", upper.display)
        assertTrue(upper.comparable!!.sameAs(lower.comparable!!))
    }

    @Test
    fun `boolean accepts chinese and english spellings`() {
        listOf("是", "有", "支持", "true", "YES", "1").forEach { raw ->
            val value = AttributeNormalizer.normalize(definition("carbon_plate"), raw)
            assertTrue("$raw 应被识别为 true", value.standardized)
            assertEquals("是", value.display)
        }
        listOf("否", "无", "不支持", "false", "No", "0").forEach { raw ->
            val value = AttributeNormalizer.normalize(definition("carbon_plate"), raw)
            assertTrue("$raw 应被识别为 false", value.standardized)
            assertEquals("否", value.display)
        }

        val unknown = AttributeNormalizer.normalize(definition("carbon_plate"), "可能吧")
        assertFalse(unknown.standardized)
        assertEquals("可能吧", unknown.display)
    }

    @Test
    fun `enum aliases collapse to one canonical option`() {
        val zh = AttributeNormalizer.normalize(definition("shoe_type"), "竞速")
        val en = AttributeNormalizer.normalize(definition("shoe_type"), "Racing")

        assertEquals("竞速", zh.display)
        assertEquals("竞速", en.display)
        assertEquals(
            (zh.comparable as ComparableValue.Choice).id,
            (en.comparable as ComparableValue.Choice).id
        )
    }

    @Test
    fun `enum never falls back to a default option`() {
        val value = AttributeNormalizer.normalize(definition("shoe_type"), "通勤")

        assertFalse(value.standardized)
        assertNull(value.comparable)
        assertEquals("通勤", value.display)
    }

    @Test
    fun `empty values are never standardized`() {
        val value = AttributeNormalizer.normalize(definition("weight"), "   ")

        assertFalse(value.standardized)
        assertTrue(value.isEmpty)
    }

    /* ---------------------------- 单位换算 ---------------------------- */

    @Test
    fun `unit conversion is symmetric and precise`() {
        assertEquals(210.0, AttributeUnits.convert(0.21, AttributeUnit.KILOGRAM, AttributeUnit.GRAM)!!, 1e-9)
        assertEquals(0.21, AttributeUnits.convert(210.0, AttributeUnit.GRAM, AttributeUnit.KILOGRAM)!!, 1e-9)
        assertEquals(8.0, AttributeUnits.convert(0.8, AttributeUnit.CENTIMETER, AttributeUnit.MILLIMETER)!!, 1e-9)
        assertEquals(0.8, AttributeUnits.convert(8.0, AttributeUnit.MILLIMETER, AttributeUnit.CENTIMETER)!!, 1e-9)
    }

    @Test
    fun `cross dimension conversion is rejected`() {
        assertNull(AttributeUnits.convert(1.0, AttributeUnit.GRAM, AttributeUnit.MILLIMETER))
        assertNull(AttributeUnits.convert(1.0, AttributeUnit.NONE, AttributeUnit.GRAM))
    }

    @Test
    fun `formatted numbers have no floating point noise`() {
        assertEquals("210 g", AttributeUnits.format(210.00000000000003, AttributeUnit.GRAM))
        assertEquals("0.8 cm", AttributeUnits.format(0.8000000000000002, AttributeUnit.CENTIMETER))
        assertEquals("8 mm", AttributeUnits.format(8.0, AttributeUnit.MILLIMETER))
    }
}
