package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.CommerceRules
import com.example.a3dcompare.data.commerce.ProductAssetType
import com.example.a3dcompare.data.commerce.ProductDetail
import com.example.a3dcompare.data.commerce.ProductVariant

/**
 * 商品上下文：槽位里「商品这一半」的状态。
 *
 * 与模型记录 / [SlotUiState] 严格分离：
 *  · 商品可以没有模型（[modelId] 为 null），此时仍然参与商品信息对比；
 *  · 模型加载失败只影响 [CompareUiState.slotA] / [CompareUiState.slotB]，不会把商品信息一并清掉；
 *  · [productId] 与 [modelId] 是两个独立的 ID 空间，绝不混用。
 *
 * 这里只存 UI 需要的快照字段（不持有 Room 实体），保证进 UI 的东西都能直接渲染。
 */
data class CompareProductContext(
    val productId: String,
    val title: String = "",
    val brand: String? = null,
    val platform: CommercePlatform = CommercePlatform.MANUAL,
    val priceMinor: Long? = null,
    val currency: String = CommerceRules.DEFAULT_CURRENCY,
    /** 本地主图绝对路径；没有图片时为 null（UI 显示占位图标）。 */
    val imagePath: String? = null,
    val variants: List<ProductVariant> = emptyList(),
    /** 当前选中的 SKU；null 表示「商品默认（不区分规格）」。 */
    val selectedVariantId: String? = null,
    /** 由商品关联解析出来的模型；null = 该商品没有可用的 3D 模型。 */
    val modelId: String? = null,
    /** 多个模型且没有主模型时的候选，非空表示需要用户自己选一个。 */
    val modelCandidates: List<ProductModelCandidate> = emptyList(),
    /** 关联记录存在但模型已不可用时的可读原因。 */
    val modelError: String? = null,
    /** 详情还在读取中（首次载入）。 */
    val loading: Boolean = false,
    /** 商品已被删除：保留占位并提示，不再展示任何商品数据。 */
    val missing: Boolean = false,
    /**
     * 商品类别 ID（如 `running_shoes`）；null = 未分类。
     * 决定比较页使用哪套标准参数。
     */
    val categoryId: String? = null,
    /**
     * 用户在编辑页**显式填写**的标准参数：parameterId -> 原始输入文本。
     *
     * 与 [attributes] 严格分开：这里只有用户主动写过的值，
     * 系统不会把 SKU 原始属性搬进来。
     */
    val standardParameters: Map<String, String> = emptyMap()
) {
    val selectedVariant: ProductVariant?
        get() = variants.firstOrNull { it.id == selectedVariantId }

    /** 参与比较的规格属性；未选 SKU 时为空表（不做任何编造）。 */
    val attributes: Map<String, String>
        get() = selectedVariant?.attributes.orEmpty()

    /** SKU 下拉按钮上的文案。 */
    val variantLabel: String
        get() = selectedVariant?.attributesText?.takeIf { it.isNotBlank() }
            ?: if (selectedVariantId == null) DEFAULT_VARIANT_LABEL else "默认规格"

    val priceText: String
        get() = CommerceRules.priceText(priceMinor, currency)

    val requiresModelChoice: Boolean
        get() = modelCandidates.isNotEmpty()

    val hasModel: Boolean
        get() = modelId != null

    /** 标题兜底，避免载入中 / 已删除时出现空标题。 */
    val titleOrPlaceholder: String
        get() = when {
            missing -> "商品已删除"
            loading -> "载入中…"
            title.isNotBlank() -> title
            else -> "未命名商品"
        }

    companion object {
        const val DEFAULT_VARIANT_LABEL = "商品默认"

        fun loading(productId: String): CompareProductContext =
            CompareProductContext(productId = productId, loading = true)

        fun missing(productId: String): CompareProductContext =
            CompareProductContext(productId = productId, missing = true)
    }
}

/** 模型候选（多个模型且无主模型时让用户选择）。 */
data class ProductModelCandidate(
    val modelId: String,
    val displayName: String
)

/**
 * 商品 → 模型 的解析结果。
 *
 * 抽成 sealed 而不是「返回一个 ID 或 null」，是因为「没有模型」和「有多个候选、
 * 需要用户决定」是两种完全不同的后续交互，用 null 表达会让 UI 只能瞎猜。
 */
internal sealed interface ProductModelResolution {
    data class Resolved(val modelId: String) : ProductModelResolution

    data object NoModel : ProductModelResolution

    data class Ambiguous(val candidates: List<ProductModelCandidate>) : ProductModelResolution

    data class Missing(val message: String) : ProductModelResolution
}

/**
 * 商品与 SKU 的模型选择规则（纯函数，无 Android 依赖，可直接 JVM 单测）。
 *
 * 规则优先级：
 *  1. 用户手动选过的模型（且仍然属于当前候选范围）→ 直接采用；
 *  2. SKU 级关联优先于商品级关联；SKU 没有专属（或全部失效）时回退到商品级；
 *  3. 候选里标记了 `isPrimary` 的模型优先；
 *  4. 只有一个候选 → 直接用它；
 *  5. 多个候选且没有主模型 → 交给用户选，**不随意挑一个**；
 *  6. 候选为空：若有失效关联给出明确错误，否则视为「没有模型」。
 */
internal object ProductModelResolver {

    const val MISSING_MODEL_MESSAGE = "关联的 3D 模型已不存在（可能已从模型库删除）"

    fun resolve(
        detail: ProductDetail,
        variantId: String?,
        manualModelId: String? = null
    ): ProductModelResolution {
        val known = detail.models.associateBy { it.id }

        val variantLinks = if (variantId == null) {
            emptyList()
        } else {
            detail.links.filter { it.variantId == variantId }
        }
        val productLinks = detail.links.filter { it.variantId == null }

        // SKU 有专属且可用的模型才用 SKU 级，否则（包含全部失效）回退到商品级
        val scopeLinks = if (variantLinks.any { known.containsKey(it.modelId) }) {
            variantLinks
        } else {
            productLinks
        }
        val candidates = scopeLinks.distinctBy { it.modelId }.filter { known.containsKey(it.modelId) }

        if (candidates.isEmpty()) {
            return if (detail.links.isNotEmpty()) {
                ProductModelResolution.Missing(MISSING_MODEL_MESSAGE)
            } else {
                ProductModelResolution.NoModel
            }
        }

        if (manualModelId != null) {
            candidates.firstOrNull { it.modelId == manualModelId }?.let {
                return ProductModelResolution.Resolved(it.modelId)
            }
        }

        candidates.firstOrNull { it.isPrimary }?.let {
            return ProductModelResolution.Resolved(it.modelId)
        }

        if (candidates.size == 1) {
            return ProductModelResolution.Resolved(candidates.first().modelId)
        }

        return ProductModelResolution.Ambiguous(
            candidates.map { link ->
                ProductModelCandidate(
                    modelId = link.modelId,
                    displayName = known[link.modelId]?.displayName ?: link.modelId
                )
            }
        )
    }
}

/** 商品详情 → 槽位商品上下文。 */
internal fun ProductDetail.toCompareContext(
    variantId: String?,
    resolution: ProductModelResolution
): CompareProductContext = CompareProductContext(
    productId = product.id,
    title = product.title,
    brand = product.brand,
    platform = product.platform,
    priceMinor = product.priceMinor,
    currency = product.currency,
    imagePath = mainImagePath(),
    variants = variants,
    selectedVariantId = variantId?.takeIf { id -> variants.any { it.id == id } },
    modelId = (resolution as? ProductModelResolution.Resolved)?.modelId,
    modelCandidates = (resolution as? ProductModelResolution.Ambiguous)?.candidates.orEmpty(),
    modelError = (resolution as? ProductModelResolution.Missing)?.message,
    categoryId = product.category,
    standardParameters = parameterValues
)

/** 列表/详情卡片的展示图：优先主图，其次任何一张已落库的本地图片。 */
internal fun ProductDetail.mainImagePath(): String? {
    val local = assets.filter {
        it.assetType != ProductAssetType.VIDEO && !it.localPath.isNullOrBlank()
    }
    val primary = local.firstOrNull { it.assetType == ProductAssetType.MAIN_IMAGE }
    return (primary ?: local.firstOrNull())?.localPath
}
