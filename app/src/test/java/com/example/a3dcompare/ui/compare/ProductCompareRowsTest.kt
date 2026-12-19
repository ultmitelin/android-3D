package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.ProductVariant
import com.example.a3dcompare.data.commerce.StockStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 商品对照表的行构建测试。
 *
 * 断言重点是三条产品约定：
 *  1. 按字段名对齐，同名属性必须落在同一行；
 *  2. 不一致要打差异标记，一致不打；
 *  3. 缺失一律留空（渲染成「暂无数据」），绝不编造默认值。
 */
class ProductCompareRowsTest {

    private fun context(
        title: String,
        brand: String? = null,
        priceMinor: Long? = null,
        attributes: Map<String, String>? = null
    ): CompareProductContext {
        val variant = attributes?.let {
            ProductVariant(
                id = "v-$title",
                productId = "p-$title",
                externalSkuId = null,
                attributes = it,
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
            selectedVariantId = variant?.id
        )
    }

    private fun List<ProductRow>.row(label: String): ProductRow = first { it.label == label }

    @Test
    fun `attribute keys are aligned by name and differences are flagged`() {
        val a = context("耳机 A", attributes = mapOf("颜色" to "黑", "重量" to "250g"))
        val b = context("耳机 B", attributes = mapOf("颜色" to "白", "重量" to "250g"))

        val rows = buildProductRows(a, b)

        assertEquals("黑", rows.row("颜色").a)
        assertEquals("白", rows.row("颜色").b)
        assertTrue(rows.row("颜色").differs)

        // 同名同值不算差异
        assertEquals("250g", rows.row("重量").a)
        assertEquals("250g", rows.row("重量").b)
        assertEquals(false, rows.row("重量").differs)
    }

    @Test
    fun `attributes only present on one side leave the other side empty`() {
        val a = context("耳机 A", attributes = mapOf("颜色" to "黑"))
        val b = context("耳机 B", attributes = mapOf("降噪深度" to "-45dB"))

        val rows = buildProductRows(a, b)

        assertEquals("", rows.row("降噪深度").a)
        assertEquals("-45dB", rows.row("降噪深度").b)
        assertEquals("黑", rows.row("颜色").a)
        assertEquals("", rows.row("颜色").b)
    }

    @Test
    fun `missing price is reported as empty instead of zero`() {
        val a = context("耳机 A", priceMinor = 129_900L)
        val b = context("耳机 B", priceMinor = null)

        val rows = buildProductRows(a, b)

        assertEquals("¥1,299.00", rows.row("价格").a)
        assertEquals("", rows.row("价格").b)
        assertTrue(rows.row("价格").differs)
    }

    @Test
    fun `missing brand is empty and equal on both sides when both lack it`() {
        val rows = buildProductRows(context("耳机 A"), context("耳机 B"))

        assertEquals("", rows.row("品牌").a)
        assertEquals("", rows.row("品牌").b)
        assertEquals(false, rows.row("品牌").differs)
        // 平台两边都没填 → 都用默认的「手工录入」，不算差异
        assertEquals(false, rows.row("平台").differs)
    }

    @Test
    fun `one side missing entirely shows empty values without inventing data`() {
        val rows = buildProductRows(context("耳机 A", priceMinor = 9_900L), null)

        assertEquals("¥99.00", rows.row("价格").a)
        assertEquals("", rows.row("价格").b)
        assertTrue(rows.row("价格").differs)
    }
}
