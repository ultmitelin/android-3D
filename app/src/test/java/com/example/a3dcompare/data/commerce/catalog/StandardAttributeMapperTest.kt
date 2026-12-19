package com.example.a3dcompare.data.commerce.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原始属性 -> 标准参数 的映射测试。
 *
 * 重点验证三件事：
 *  1. 中英文不同写法能落到同一个标准 ID；
 *  2. 不同语义的参数绝不合并；
 *  3. 一个商品里多个原始字段指向同一标准参数时，检测冲突而不是静默选一个。
 */
class StandardAttributeMapperTest {

    private val schema = CategoryRegistry.runningShoes

    @Test
    fun `different spellings of the same attribute land on one standard id`() {
        val left = StandardAttributeMapper.resolve(
            schema,
            rawAttributes = mapOf("中底材料" to "PEBA")
        )
        val right = StandardAttributeMapper.resolve(
            schema,
            rawAttributes = mapOf("Midsole" to "PEBA")
        )

        assertEquals("PEBA", left.field("midsole_material")?.display)
        assertEquals("PEBA", right.field("midsole_material")?.display)
        assertTrue(left.fields.isEmpty().not())
        // 两边都没有未映射字段
        assertTrue(left.unmatched.isEmpty())
        assertTrue(right.unmatched.isEmpty())
    }

    @Test
    fun `weight in different units lands on the same standard value`() {
        val left = StandardAttributeMapper.resolve(schema, mapOf("单只重量" to "0.21 kg"))
        val right = StandardAttributeMapper.resolve(schema, mapOf("Weight" to "210g"))

        val leftValue = left.field("weight")!!
        val rightValue = right.field("weight")!!
        assertEquals("210 g", leftValue.display)
        assertEquals("210 g", rightValue.display)
        assertTrue(StandardAttributeMapper.sameValue(leftValue.value, rightValue.value))
        // 原始文本必须保留，方便追溯
        assertEquals("0.21 kg", leftValue.value.rawText)
        assertEquals("210g", rightValue.value.rawText)
        assertEquals("单只重量", leftValue.sourceName)
        assertEquals("Weight", rightValue.sourceName)
    }

    @Test
    fun `different parameters are never merged`() {
        val fields = StandardAttributeMapper.resolve(
            schema,
            mapOf(
                "鞋跟落差" to "8mm",
                "前掌厚度" to "30mm",
                "后跟厚度" to "38mm"
            )
        )

        assertEquals(3, fields.fields.size)
        assertEquals("8 mm", fields.field("heel_drop")?.display)
        assertEquals("30 mm", fields.field("stack_height_forefoot")?.display)
        assertEquals("38 mm", fields.field("stack_height_heel")?.display)
    }

    @Test
    fun `unknown attributes are preserved verbatim`() {
        val fields = StandardAttributeMapper.resolve(
            schema,
            mapOf("配色" to "荧光绿", "中底材料" to "PEBA")
        )

        assertEquals(mapOf("配色" to "荧光绿"), fields.unmatched)
        assertEquals("PEBA", fields.field("midsole_material")?.display)
    }

    @Test
    fun `two raw fields mapping to the same standard parameter with different values conflict`() {
        val fields = StandardAttributeMapper.resolve(
            schema,
            mapOf("中底材料" to "PEBA", "中底科技" to "EVA")
        )

        val conflict = fields.conflicts["midsole_material"]
        assertNotNull("必须检测到映射冲突", conflict)
        assertEquals(2, conflict!!.sources.size)
        assertTrue(conflict.message.contains("PEBA"))
        assertTrue(conflict.message.contains("EVA"))
        // 第一个出现的值被采用，但绝不被覆盖成 EVA
        assertEquals("PEBA", fields.field("midsole_material")?.display)
    }

    @Test
    fun `two raw fields mapping to the same value do not block comparison`() {
        val fields = StandardAttributeMapper.resolve(
            schema,
            mapOf("中底材料" to "PEBA", "中底科技" to "peba")
        )

        assertEquals("PEBA", fields.field("midsole_material")?.display)
        assertNull("取值一致只是溯源信息，不应算冲突", fields.conflicts["midsole_material"])
    }

    @Test
    fun `explicit standard parameters win over raw aliases`() {
        val fields = StandardAttributeMapper.resolve(
            schema,
            rawAttributes = mapOf("重量" to "200g"),
            explicitParameters = mapOf("weight" to "0.2 kg")
        )

        val value = fields.field("weight")!!
        assertEquals("200 g", value.display)
        assertNull("显式填写的参数没有原始字段名", value.sourceName)
        // 两者一致，不构成冲突
        assertNull(fields.conflicts["weight"])
    }

    @Test
    fun `explicit standard parameters are kept even when the raw value disagrees`() {
        val fields = StandardAttributeMapper.resolve(
            schema,
            rawAttributes = mapOf("重量" to "215g"),
            explicitParameters = mapOf("weight" to "210 g")
        )

        // 用户显式填写的标准参数优先，但冲突会被记录，不会被悄悄吞掉
        assertEquals("210 g", fields.field("weight")?.display)
        assertNotNull(fields.conflicts["weight"])
    }

    @Test
    fun `unknown explicit parameter ids are ignored`() {
        val fields = StandardAttributeMapper.resolve(
            schema,
            explicitParameters = mapOf("not_a_parameter" to "1")
        )

        assertTrue(fields.fields.isEmpty())
    }

    @Test
    fun `mapping never mutates the input map`() {
        val raw = mutableMapOf("重量" to "210g", "配色" to "黑")
        StandardAttributeMapper.resolve(schema, raw)

        assertEquals(mapOf("重量" to "210g", "配色" to "黑"), raw)
    }

    @Test
    fun `unstandardizable values stay visible with a reason`() {
        val fields = StandardAttributeMapper.resolve(schema, mapOf("重量" to "0.4 斤"))

        val value = fields.field("weight")!!
        assertFalse(value.standardized)
        assertEquals("0.4 斤", value.display)
        assertNotNull(value.value.reason)
    }
}
