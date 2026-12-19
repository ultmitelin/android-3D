package com.example.a3dcompare.data.commerce

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 商品业务纯规则测试：所有断言都对应 UI 上会看到的一句提示。 */
class CommerceRulesTest {

    /* ------------------------------ 商品 ------------------------------ */

    @Test
    fun validate_acceptsMinimalDraft() {
        assertNull(CommerceRules.validate(ProductDraft(title = "降噪耳机")))
    }

    @Test
    fun validate_rejectsBlankTitle() {
        assertEquals("商品标题不能为空", CommerceRules.validate(ProductDraft(title = "   ")))
    }

    @Test
    fun validate_rejectsTooLongTitle() {
        val title = "耳".repeat(CommerceDefaults.MAX_TITLE_LENGTH + 1)
        assertEquals(
            "商品标题不能超过 ${CommerceDefaults.MAX_TITLE_LENGTH} 个字符",
            CommerceRules.validate(ProductDraft(title = title))
        )
    }

    @Test
    fun validate_rejectsTooLongDescription() {
        val description = "a".repeat(CommerceDefaults.MAX_TEXT_LENGTH + 1)
        assertNotNull(CommerceRules.validate(ProductDraft(title = "耳机", description = description)))
    }

    @Test
    fun validate_priceBounds() {
        assertEquals("价格不能为负数", CommerceRules.validatePrice(-1L))
        assertNull(CommerceRules.validatePrice(0L))
        assertEquals("价格超出合理范围", CommerceRules.validatePrice(CommerceDefaults.MAX_PRICE_MINOR + 1))
        assertNull(CommerceRules.validatePrice(null))
    }

    @Test
    fun validate_currencyWhitelist() {
        assertNull(CommerceRules.validate(ProductDraft(title = "耳机", currency = "cny")))
        assertNull(CommerceRules.validate(ProductDraft(title = "耳机", currency = "  ")))
        assertEquals(
            "货币代码不支持，可用：CNY / EUR / HKD / JPY / USD",
            CommerceRules.validate(ProductDraft(title = "耳机", currency = "XYZ"))
        )
    }

    @Test
    fun validate_rejectsDangerousPurchaseUrl() {
        val expected = "购买链接需以 http:// 或 https:// 开头"
        assertEquals(expected, CommerceRules.validate(ProductDraft(title = "耳机", purchaseUrl = "javascript:void(0)")))
        assertEquals(expected, CommerceRules.validate(ProductDraft(title = "耳机", purchaseUrl = "file:///etc/passwd")))
        assertEquals(expected, CommerceRules.validate(ProductDraft(title = "耳机", purchaseUrl = "https://")))
        assertNull(CommerceRules.validate(ProductDraft(title = "耳机", purchaseUrl = "https://item.taobao.com/item.htm?id=1")))
    }

    @Test
    fun validate_rejectsEmptyTagEntries() {
        assertNotNull(CommerceRules.validate(ProductDraft(title = "耳机", tags = listOf("耳机", " "))))
    }

    /* ------------------------------ URL ------------------------------ */

    @Test
    fun normalizeUrl_trimsAndKeepsAbsoluteHttpLinks() {
        assertEquals(
            "https://item.jd.com/1.html",
            CommerceRules.normalizeUrl("  https://item.jd.com/1.html ")
        )
        assertEquals("http://m.tb.cn/h.abc", CommerceRules.normalizeUrl("http://m.tb.cn/h.abc"))
        assertNull(CommerceRules.normalizeUrl("   "))
        assertNull(CommerceRules.normalizeUrl(null))
        assertNull(CommerceRules.normalizeUrl("item.jd.com/1.html"))
    }

    /* ------------------------------ 标签 ------------------------------ */

    @Test
    fun tags_parseAndEncodeRoundTrip() {
        val tags = CommerceRules.parseTags(" 耳机，降噪, 耳机 \n 无线 ")
        assertEquals(listOf("耳机", "降噪", "无线"), tags)
        assertEquals("耳机,降噪,无线", CommerceRules.encodeTags(tags))
        assertTrue(CommerceRules.parseTags(null).isEmpty())
    }

    /* ------------------------------- SKU ------------------------------ */

    @Test
    fun validateVariant_rejectsBlankAttributeKeyOrValue() {
        assertEquals(
            "规格属性的名称和取值都不能为空",
            CommerceRules.validate(ProductVariantDraft(attributes = mapOf("颜色" to " ")))
        )
        assertEquals(
            "规格属性的名称和取值都不能为空",
            CommerceRules.validate(ProductVariantDraft(attributes = mapOf("" to "黑")))
        )
        assertNull(CommerceRules.validate(ProductVariantDraft(attributes = mapOf("颜色" to "曜石黑"))))
    }

    @Test
    fun validateVariant_rejectsTooManyAttributes() {
        val attributes = (1..17).associate { "k$it" to "v$it" }
        assertEquals("规格属性最多 16 项", CommerceRules.validate(ProductVariantDraft(attributes = attributes)))
    }

    /* ------------------------------- 素材 ----------------------------- */

    @Test
    fun validateAsset_requiresSomeLocation() {
        assertEquals("素材需要提供远端地址或本地路径", CommerceRules.validate(ProductAssetDraft()))
        assertNull(CommerceRules.validate(ProductAssetDraft(assetUrl = "https://img.example.com/a.jpg")))
        assertNull(CommerceRules.validate(ProductAssetDraft(localPath = "filesDir/models/a.glb")))
        assertEquals(
            "素材地址需以 http:// 或 https:// 开头",
            CommerceRules.validate(ProductAssetDraft(assetUrl = "data:image/png;base64,AAAA"))
        )
    }

    /* ------------------------------- 价格 ----------------------------- */

    @Test
    fun priceText_formatsMinorUnits() {
        assertEquals("¥1,299.00", CommerceRules.priceText(129_900L))
        assertEquals("¥0.01", CommerceRules.priceText(1L))
        assertEquals("$12.30", CommerceRules.priceText(1_230L, currency = "USD"))
        assertEquals("价格未知", CommerceRules.priceText(null))
    }

    @Test
    fun priceText_fallsBackToCodeForUnknownCurrency() {
        assertFalse(CommerceRules.priceText(100L, currency = "AUD").startsWith("¥"))
        assertTrue(CommerceRules.priceText(100L, currency = "AUD").contains("AUD"))
    }

    @Test
    fun normalizeCurrency_uppercasesKnownCodes() {
        assertEquals("CNY", CommerceRules.normalizeCurrency("cny"))
        assertEquals("CNY", CommerceRules.normalizeCurrency(""))
        assertNull(CommerceRules.normalizeCurrency("RMB"))
    }

    /* --------------------------- 价格输入解析 --------------------------- */

    @Test
    fun parsePriceInput_acceptsPlainAndDecimalInput() {
        assertEquals(129_900L, CommerceRules.parsePriceInput("1299"))
        assertEquals(129_900L, CommerceRules.parsePriceInput("1299.00"))
        assertEquals(12_999L, CommerceRules.parsePriceInput(" 129.99 "))
        // "¥1,230" 是 1230 元 -> 123000 分（千分位逗号与货币符号要被吃掉）
        assertEquals(123_000L, CommerceRules.parsePriceInput("¥1,230"))
        assertEquals(0L, CommerceRules.parsePriceInput("0"))
        assertNull(CommerceRules.parsePriceInput(""))
        assertNull(CommerceRules.parsePriceInput("   "))
        assertNull(CommerceRules.parsePriceInput(null))
    }

    @Test
    fun parsePriceInput_rejectsMoreThanTwoDecimalsAndGarbage() {
        assertNull(CommerceRules.parsePriceInput("12.345"))
        assertNull(CommerceRules.parsePriceInput("abc"))
        assertNull(CommerceRules.parsePriceInput("12..3"))
    }

    @Test
    fun priceInputError_isSilentWhenBlankAndExplainsWhenBad() {
        assertNull(CommerceRules.priceInputError(""))
        assertNull(CommerceRules.priceInputError("1299.00"))
        assertEquals(
            "价格格式不正确，最多两位小数，例如 1299 或 1299.00",
            CommerceRules.priceInputError("12.345")
        )
        assertEquals("价格不能为负数", CommerceRules.priceInputError("-5"))
    }

    @Test
    fun priceInputText_roundTripsMinorUnits() {
        assertEquals("1299.00", CommerceRules.priceInputText(129_900L))
        assertEquals("0.01", CommerceRules.priceInputText(1L))
        assertEquals("", CommerceRules.priceInputText(null))
        // 回填后再解析必须得到同一个值（编辑页不会因为格式化而改价）
        assertEquals(129_900L, CommerceRules.parsePriceInput(CommerceRules.priceInputText(129_900L)))
    }
}
