package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.ProductVariant
import com.example.a3dcompare.data.commerce.StockStatus
import com.example.a3dcompare.data.commerce.catalog.CategoryRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 标准参数对照行测试（纯函数，不依赖 Compose）。
 *
 * 覆盖需求里最关键的几条：
 *  · 不同品牌/平台的同一参数能对齐（中底材料 = Midsole）；
 *  · 不同语义的参数不会被错误合并；
 *  · 缺失显示空（UI 渲染成「暂无数据」），绝不编造；
 *  · 没有类别、没有模型时都还能正常比较。
 */
class StandardAttributeRowsTest {

    private fun context(
        title: String,
        category: String? = CategoryRegistry.RUNNING_SHOES,
        attributes: Map<String, String> = emptyMap(),
        parameters: Map<String, String> = emptyMap(),
        brand: String? = null,
        priceMinor: Long? = null,
        modelId: String? = null
    ): CompareProductContext {
        val variant = if (attributes.isEmpty()) {
            null
        } else {
            ProductVariant(
                id = "v-$title",
                productId = "p-$title",
                externalSkuId = null,
                attributes = attributes,
                priceMinor = null,
                stockStatus = StockStatus.UNKNOWN,
                createdAt = 0L,
                updatedAt = 0L
            )
        }
        return CompareProductContext(
            productId = "p-$title",
            title = title,
            brand = brand,
            platform = CommercePlatform.MANUAL,
            priceMinor = priceMinor,
            variants = listOfNotNull(variant),
            selectedVariantId = variant?.id,
            modelId = modelId,
            categoryId = category,
            standardParameters = parameters
        )
    }

    private fun List<ProductRow>.row(label: String): ProductRow = first { it.label == label }

    private fun List<ProductRow>.has(label: String): Boolean = any { it.label == label }

    @Test
    fun `different brands with chinese and english names are aligned on the same row`() {
        val a = context("鞋 A", attributes = mapOf("中底材料" to "PEBA"))
        val b = context("鞋 B", attributes = mapOf("Midsole" to "peba"))

        val rows = buildProductRows(a, b)

        val row = rows.row("中底材料")
        assertTrue(row.standard)
        assertEquals("PEBA", row.a)
        assertEquals("peba", row.b)
        // 文本按折叠大小写比较 -> 不算差异
        assertFalse(row.differs)
        assertTrue(row.note!!.contains("原始字段"))
    }

    @Test
    fun `weights in different units are compared after normalization`() {
        val a = context("鞋 A", attributes = mapOf("单只重量" to "0.21 kg"))
        val b = context("鞋 B", attributes = mapOf("Weight" to "210g"))

        val rows = buildProductRows(a, b)

        val row = rows.row("单只重量")
        assertEquals("210 g", row.a)
        assertEquals("210 g", row.b)
        assertFalse("换算后相等不应标记为差异", row.differs)
    }

    @Test
    fun `different weights are marked as differences`() {
        val a = context("鞋 A", attributes = mapOf("单只重量" to "210g"))
        val b = context("鞋 B", attributes = mapOf("Weight" to "0.25 kg"))

        val row = buildProductRows(a, b).row("单只重量")

        assertEquals("210 g", row.a)
        assertEquals("250 g", row.b)
        assertTrue(row.differs)
    }

    @Test
    fun `different standard parameters are never merged into one row`() {
        val a = context("鞋 A", attributes = mapOf("鞋跟落差" to "8mm"))
        val b = context("鞋 B", attributes = mapOf("前掌厚度" to "30mm"))

        val rows = buildProductRows(a, b)

        assertEquals("8 mm", rows.row("鞋跟落差").a)
        assertEquals("", rows.row("鞋跟落差").b)
        assertEquals("", rows.row("前掌厚度").a)
        assertEquals("30 mm", rows.row("前掌厚度").b)
        assertFalse(rows.has("中底材料"))
    }

    @Test
    fun `missing side is empty so the UI can render no data`() {
        val a = context("鞋 A", attributes = mapOf("碳板" to "是"))
        val b = context("鞋 B")

        val row = buildProductRows(a, b).row("碳板")

        assertEquals("是", row.a)
        assertEquals("", row.b)
        assertTrue(row.differs)
    }

    @Test
    fun `mapped attributes are not duplicated as raw rows`() {
        val a = context("鞋 A", attributes = mapOf("中底材料" to "PEBA"))
        val b = context("鞋 B", attributes = mapOf("中底科技" to "EVA"))

        val rows = buildProductRows(a, b)

        assertEquals(1, rows.count { it.label == "中底材料" })
        assertFalse(rows.has("中底科技"))
    }

    @Test
    fun `unmapped attributes keep their original names`() {
        val a = context("鞋 A", attributes = mapOf("配色" to "荧光绿", "中底材料" to "PEBA"))
        val b = context("鞋 B", attributes = mapOf("配色" to "黑"))

        val rows = buildProductRows(a, b)

        val raw = rows.row("配色")
        assertFalse(raw.standard)
        assertEquals("荧光绿", raw.a)
        assertEquals("黑", raw.b)
        assertTrue(raw.differs)
    }

    @Test
    fun `uncategorized products fall back to raw attribute comparison`() {
        val a = context("鞋 A", category = null, attributes = mapOf("中底材料" to "PEBA"))
        val b = context("鞋 B", category = null, attributes = mapOf("Midsole" to "EVA"))

        val rows = buildProductRows(a, b)

        // 未分类时不做标准化：两个字段名各自成行，行为与改造前一致
        assertEquals("PEBA", rows.row("中底材料").a)
        assertEquals("EVA", rows.row("Midsole").b)
        assertFalse(rows.row("中底材料").standard)
    }

    @Test
    fun `explicitly stored parameters are used when there is no raw attribute`() {
        val a = context("鞋 A", parameters = mapOf("weight" to "0.21 kg"))
        val b = context("鞋 B", attributes = mapOf("重量" to "210 g"))

        val row = buildProductRows(a, b).row("单只重量")

        assertEquals("210 g", row.a)
        assertEquals("210 g", row.b)
        assertFalse(row.differs)
        // 显式参数没有原始字段名，只有 B 侧有可追溯来源
        assertTrue(row.note!!.contains("重量"))
    }

    @Test
    fun `conflicting raw fields surface a warning message`() {
        val a = context(
            "鞋 A",
            attributes = mapOf("中底材料" to "PEBA", "中底科技" to "EVA")
        )
        val b = context("鞋 B", attributes = mapOf("Midsole" to "PEBA"))

        val row = buildProductRows(a, b).row("中底材料")

        assertTrue(row.note!!.contains("不一致"))
    }

    @Test
    fun `unstandardizable values are shown as-is with a reason`() {
        val a = context("鞋 A", attributes = mapOf("单只重量" to "0.4 斤"))
        val b = context("鞋 B", attributes = mapOf("Weight" to "210g"))

        val row = buildProductRows(a, b).row("单只重量")

        assertEquals("0.4 斤", row.a)
        assertEquals("210 g", row.b)
        assertTrue(row.differs)
        assertTrue(row.note!!.contains("未标准化"))
    }

    @Test
    fun `products without any 3D model still compare on standard parameters`() {
        val a = context("鞋 A", attributes = mapOf("中底材料" to "PEBA"), modelId = null)
        val b = context("鞋 B", attributes = mapOf("Midsole" to "PEBA"), modelId = null)

        assertFalse(a.hasModel)
        assertFalse(b.hasModel)

        val rows = buildProductRows(a, b)

        assertEquals("PEBA", rows.row("中底材料").a)
        assertEquals("PEBA", rows.row("中底材料").b)
    }

    @Test
    fun `one categorized side is enough to standardize both sides`() {
        val a = context("鞋 A", attributes = mapOf("中底材料" to "PEBA"))
        val b = context("鞋 B", category = null, attributes = mapOf("Midsole" to "PEBA"))

        val rows = buildProductRows(a, b)

        val row = rows.row("中底材料")
        assertTrue(row.standard)
        assertEquals("PEBA", row.b)
    }

    @Test
    fun `standard rows come before raw rows and are ordered by schema`() {
        val a = context(
            "鞋 A",
            attributes = mapOf("配色" to "黑", "中底材料" to "PEBA", "碳板" to "是")
        )
        val b = context("鞋 B", attributes = mapOf("中底材料" to "EVA"))

        val labels = buildProductRows(a, b).map { it.label }

        val midsoleIndex = labels.indexOf("中底材料")
        val carbonIndex = labels.indexOf("碳板")
        val rawIndex = labels.indexOf("配色")
        assertTrue(midsoleIndex < carbonIndex)
        assertTrue(carbonIndex < rawIndex)
        // 商品本体字段仍在最前面
        assertEquals("品牌", labels.first())
    }

    @Test
    fun `no standard rows are produced when neither side has data`() {
        val a = context("鞋 A")
        val b = context("鞋 B")

        val rows = buildProductRows(a, b)

        // 只剩品牌/平台/价格/SKU 四行商品本体字段，不会凭空冒出 9 行「暂无数据」
        assertEquals(4, rows.size)
        assertTrue(rows.none { it.standard })
    }
}
