package com.example.a3dcompare.data.commerce

import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/** Commerce 层的常量与哨兵值。 */
object CommerceDefaults {
    /** ISO 4217；当前主战场是中国电商，默认人民币。 */
    const val DEFAULT_CURRENCY = "CNY"

    /**
     * 关联表中 [com.example.a3dcompare.data.db.ProductModelRelationEntity.variantId] 的哨兵值。
     *
     * 用空串而不是 NULL：SQLite 唯一索引把 NULL 当成互不相等，无法阻止重复插入。
     */
    const val PRODUCT_LEVEL_SCOPE = ""

    /** 价格上限（1 亿元，单位分），防手滑输入天文数字撑破界面。 */
    const val MAX_PRICE_MINOR = 10_000_000_000L

    const val MAX_TITLE_LENGTH = 120
    const val MAX_TEXT_LENGTH = 4_000
    const val MAX_TAG_COUNT = 20
}

/**
 * Commerce 业务规则（纯函数，无 Android / Room 依赖，可直接 JVM 单测）。
 *
 * 所有校验返回 `null` 表示通过，否则返回可直接展示给用户的中文原因——
 * 上层不需要再拼错误文案。
 */
object CommerceRules {

    val DEFAULT_CURRENCY: String get() = CommerceDefaults.DEFAULT_CURRENCY

    private val currencySymbols = mapOf(
        "CNY" to "¥",
        "USD" to "$",
        "HKD" to "HK$",
        "EUR" to "€",
        "JPY" to "¥"
    )

    /** 支持的货币代码（白名单，避免写入脏数据）。 */
    val supportedCurrencies: Set<String> = currencySymbols.keys

    /* ------------------------------ 商品 ------------------------------ */

    fun validate(draft: ProductDraft): String? {
        if (draft.title.trim().isEmpty()) {
            return "商品标题不能为空"
        }
        if (draft.title.trim().length > CommerceDefaults.MAX_TITLE_LENGTH) {
            return "商品标题不能超过 ${CommerceDefaults.MAX_TITLE_LENGTH} 个字符"
        }
        if ((draft.description?.length ?: 0) > CommerceDefaults.MAX_TEXT_LENGTH) {
            return "商品描述不能超过 ${CommerceDefaults.MAX_TEXT_LENGTH} 个字符"
        }
        // 空串视为「用默认货币」；非空则必须在白名单内
        if (draft.currency.isNotBlank() && normalizeCurrency(draft.currency) == null) {
            return "货币代码不支持，可用：${supportedCurrencies.sorted().joinToString(" / ")}"
        }
        validatePrice(draft.priceMinor)?.let { return it }
        if (draft.tags.size > CommerceDefaults.MAX_TAG_COUNT) {
            return "标签最多 ${CommerceDefaults.MAX_TAG_COUNT} 个"
        }
        if (draft.tags.any { it.trim().isEmpty() }) {
            return "标签不能为空串"
        }
        if (!draft.purchaseUrl.isNullOrBlank() && normalizeUrl(draft.purchaseUrl) == null) {
            return "购买链接需以 http:// 或 https:// 开头"
        }
        if ((draft.externalProductId?.length ?: 0) > 128) {
            return "平台商品 ID 过长"
        }
        return null
    }

    fun validatePrice(priceMinor: Long?): String? = when {
        priceMinor == null -> null
        priceMinor < 0L -> "价格不能为负数"
        priceMinor > CommerceDefaults.MAX_PRICE_MINOR -> "价格超出合理范围"
        else -> null
    }

    /* ------------------------------- SKU ------------------------------ */

    fun validate(draft: ProductVariantDraft): String? {
        validatePrice(draft.priceMinor)?.let { return it }
        if ((draft.externalSkuId?.length ?: 0) > 128) {
            return "平台 SKU ID 过长"
        }
        if (draft.attributes.size > 16) {
            return "规格属性最多 16 项"
        }
        if (draft.attributes.any { (key, value) -> key.isBlank() || value.isBlank() }) {
            return "规格属性的名称和取值都不能为空"
        }
        return null
    }

    /* ------------------------------- 素材 ------------------------------ */

    fun validate(draft: ProductAssetDraft): String? {
        if (draft.assetUrl.isNullOrBlank() && draft.localPath.isNullOrBlank()) {
            return "素材需要提供远端地址或本地路径"
        }
        val url = draft.assetUrl
        if (!url.isNullOrBlank() && normalizeUrl(url) == null) {
            return "素材地址需以 http:// 或 https:// 开头"
        }
        return null
    }

    /* ----------------------------- 规范化 ----------------------------- */

    /** 货币代码大写化 + 白名单校验；不支持返回 null。 */
    fun normalizeCurrency(value: String?): String? {
        val code = value?.trim()?.uppercase(Locale.US).orEmpty()
        if (code.isEmpty()) return CommerceDefaults.DEFAULT_CURRENCY
        return code.takeIf { it in supportedCurrencies }
    }

    /**
     * 仅允许 http/https 的绝对链接。
     *
     * 电商链接几乎全是 http(s)；顺手挡掉 `javascript:` / `file://` 这类
     * 可能被后续 WebView 直接加载的危险 scheme。
     */
    fun normalizeUrl(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        // 至少要有主机名，例如 "https://" 这种残体不算合法
        val host = trimmed.substringAfter("://", "").substringBefore('/').substringBefore('?')
        if (host.isEmpty() || !host.contains('.')) return null
        return trimmed
    }

    fun normalizeOptionalText(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }

    fun normalizeExternalId(value: String?): String? = normalizeOptionalText(value)

    /** 标签解析：逗号（中英文）/换行都当分隔符，去重保序。 */
    fun parseTags(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',', '，', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun encodeTags(tags: List<String>): String =
        tags.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")

    /**
     * 价格文本，例如 129900（分）-> "¥1,299.00"。
     *
     * 只支持小数点后两位的货币（人民币 / 美元 / 港币 / 欧元）；日元虽然只有 0 位小数，
     * 但本轮没有日本市场，不做特殊处理，先按两位显示保持一致。
     */
    fun priceText(priceMinor: Long?, currency: String = CommerceDefaults.DEFAULT_CURRENCY): String {
        if (priceMinor == null) return "价格未知"
        val amount = BigDecimal.valueOf(priceMinor).movePointLeft(2)
        val format = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
        val symbol = currencySymbols[currency.uppercase(Locale.US)] ?: "${currency.uppercase(Locale.US)} "
        return symbol + format.format(amount)
    }

    /** 货币符号，未支持的代码返回代码本身（例如 "AUD "）。 */
    fun currencySymbol(currency: String): String {
        val code = currency.uppercase(Locale.US)
        return currencySymbols[code] ?: "$code "
    }

    /**
     * 把用户输入的价格文本解析成最小货币单位的整数。
     *
     * 规则：
     *  · 空白视为「未填价格」→ null；
     *  · 容忍前后空格、货币符号、千分位逗号；
     *  · 超过两位小数直接判非法（不做静默取舍，避免用户以为自己填的价格被采用）；
     *  · 非法输入返回 null，由调用方展示 [priceInputError]。
     */
    fun parsePriceInput(raw: String?): Long? {
        val cleaned = raw?.trim().orEmpty()
            .replace("¥", "")
            .replace("$", "")
            .replace(",", "")
            .trim()
        if (cleaned.isEmpty()) return null

        val decimal = cleaned.toBigDecimalOrNull() ?: return null
        if (decimal.scale() > 2) return null
        return decimal.movePointRight(2).toLong()
    }

    /** 输入校验用：不合法时返回可直接展示的原因，合法（或留空）返回 null。 */
    fun priceInputError(raw: String?): String? {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val parsed = parsePriceInput(cleaned) ?: return "价格格式不正确，最多两位小数，例如 1299 或 1299.00"
        return validatePrice(parsed)
    }

    /** 回填编辑表单：129900 -> "1299.00"；null -> ""。 */
    fun priceInputText(priceMinor: Long?): String {
        if (priceMinor == null) return ""
        return BigDecimal.valueOf(priceMinor).movePointLeft(2).setScale(2).toPlainString()
    }
}
