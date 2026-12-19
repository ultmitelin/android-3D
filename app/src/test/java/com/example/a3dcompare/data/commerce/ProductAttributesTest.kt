package com.example.a3dcompare.data.commerce

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SKU 属性编解码：必须能容纳中文、特殊字符，并且对脏数据完全容错。 */
class ProductAttributesTest {

    @Test
    fun encode_emptyMapIsEmptyJsonObject() {
        assertEquals("{}", ProductAttributes.encode(emptyMap()))
    }

    @Test
    fun encode_isDeterministicForSameContent() {
        val first = ProductAttributes.encode(linkedMapOf("尺寸" to "M", "颜色" to "曜石黑"))
        val second = ProductAttributes.encode(linkedMapOf("颜色" to "曜石黑", "尺寸" to "M"))

        assertEquals(first, second)
        assertTrue(first.contains("颜色"))
    }

    @Test
    fun encodeDecode_roundTrip() {
        val attributes = mapOf("颜色" to "曜石黑", "接口" to "USB-C / 3.5mm", "备注" to "含\"引号\"与|竖线")
        val decoded = ProductAttributes.decode(ProductAttributes.encode(attributes))

        assertEquals(attributes, decoded)
    }

    @Test
    fun decode_isTolerantForDirtyData() {
        assertEquals(ProductAttributes.EMPTY, ProductAttributes.decode(null))
        assertEquals(ProductAttributes.EMPTY, ProductAttributes.decode(""))
        assertEquals(ProductAttributes.EMPTY, ProductAttributes.decode("[]"))
        assertEquals(ProductAttributes.EMPTY, ProductAttributes.decode("{not json"))
        // 空值属性被丢弃，不污染 UI
        assertEquals(mapOf("颜色" to "黑"), ProductAttributes.decode("""{"颜色":"黑","尺寸":""}"""))
    }

    @Test
    fun parseUserInput_supportsChineseSeparators() {
        val parsed = ProductAttributes.parseUserInput("颜色=曜石黑；尺寸：M，接口:USB-C")

        assertEquals(mapOf("颜色" to "曜石黑", "尺寸" to "M", "接口" to "USB-C"), parsed)
        assertTrue(ProductAttributes.parseUserInput("随便写点什么").isEmpty())
        assertTrue(ProductAttributes.parseUserInput(null).isEmpty())
    }
}
