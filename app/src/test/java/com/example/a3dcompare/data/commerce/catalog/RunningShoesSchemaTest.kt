package com.example.a3dcompare.data.commerce.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跑鞋 Schema 的自洽性测试。
 *
 * Schema 是所有映射和比较的地基，一旦出现「别名重复」「单位不合法」「显示顺序重复」，
 * 上层表现会非常隐蔽（某个参数永远对不上）。所以把这些约束固化成断言。
 */
class RunningShoesSchemaTest {

    private val schema = CategoryRegistry.runningShoes

    @Test
    fun `contains exactly the agreed running shoe parameters`() {
        assertEquals(
            listOf(
                "weight",
                "midsole_material",
                "stack_height_forefoot",
                "stack_height_heel",
                "heel_drop",
                "upper_material",
                "outsole_material",
                "carbon_plate",
                "shoe_type"
            ),
            schema.orderedAttributes.map { it.id }
        )
    }

    @Test
    fun `ids and display orders are unique`() {
        assertEquals(schema.attributes.size, schema.attributes.map { it.id }.toSet().size)
        assertEquals(
            schema.attributes.size,
            schema.attributes.map { it.displayOrder }.toSet().size
        )
    }

    @Test
    fun `every alias belongs to exactly one parameter`() {
        val owners = mutableMapOf<String, String>()
        schema.attributes.forEach { definition ->
            val names = listOf(definition.label, definition.englishName, definition.id) +
                definition.aliases.map { it.name }
            names.forEach { name ->
                val key = AttributeNames.normalize(name)
                assertTrue("别名「$name」规范化后为空", key.isNotEmpty())
                val owner = owners.putIfAbsent(key, definition.id)
                assertTrue(
                    "别名「$name」同时属于 $owner 与 ${definition.id}，会导致参数错误合并",
                    owner == null || owner == definition.id
                )
            }
        }
    }

    @Test
    fun `number parameters declare a measurable standard unit`() {
        schema.attributes.filter { it.valueType == AttributeValueType.NUMBER }.forEach { definition ->
            assertTrue("${definition.id} 应声明标准单位", definition.hasUnits)
            assertTrue("${definition.id} 的标准单位必须可换算", definition.standardUnit.isMeasurable)
            definition.acceptedUnits.forEach { unit ->
                assertEquals(
                    "${definition.id} 的可接受单位必须同量纲",
                    definition.standardUnit.dimension,
                    unit.dimension
                )
            }
        }
    }

    @Test
    fun `non number parameters do not declare units`() {
        schema.attributes
            .filter { it.valueType != AttributeValueType.NUMBER }
            .forEach { assertNull("${it.id} 不应带单位", it.standardUnit.takeIf { u -> u.isMeasurable }) }
    }

    @Test
    fun `enum parameters declare options`() {
        schema.attributes.filter { it.valueType == AttributeValueType.ENUM }.forEach { definition ->
            assertTrue("${definition.id} 需要至少一个选项", definition.options.isNotEmpty())
            assertEquals(
                "${definition.id} 的选项 ID 必须唯一",
                definition.options.size,
                definition.options.map { it.id }.toSet().size
            )
        }
    }

    @Test
    fun `every parameter has a readable label and category lookup is safe`() {
        schema.attributes.forEach { definition ->
            assertNotNull(definition.label)
            assertTrue(definition.label.isNotBlank())
        }
        assertNotNull(CategoryRegistry.category(CategoryRegistry.RUNNING_SHOES))
        assertNull(CategoryRegistry.category(null))
        assertNull(CategoryRegistry.category("unknown_category"))
        assertEquals(CategorySelection.UNCATEGORIZED_LABEL, CategoryRegistry.labelOf(null))
        assertEquals("跑鞋", CategoryRegistry.labelOf(CategoryRegistry.RUNNING_SHOES))
    }

    @Test
    fun `category selection sanitizes unknown ids to null`() {
        assertNull(CategorySelection.sanitize(null))
        assertNull(CategorySelection.sanitize(""))
        assertNull(CategorySelection.sanitize("phone"))
        assertEquals(
            CategoryRegistry.RUNNING_SHOES,
            CategorySelection.sanitize(CategoryRegistry.RUNNING_SHOES)
        )
        // 编辑页第一项必须是未分类，保证「不选类别」这条路径永远可达
        assertNull(CategorySelection.options.first().first)
    }
}
