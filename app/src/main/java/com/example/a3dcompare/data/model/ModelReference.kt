package com.example.a3dcompare.data.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * 一条「商品 / SKU → 模型」的引用。
 *
 * 这是删除模型时**唯一**可信的事实来源：它区分商品级关联与 SKU 专属关联、
 * 是否为主展示模型，并带有足以让用户认出是哪件商品的展示信息。
 *
 * [variantId] 为 null 表示商品级关联；非 null 表示该 SKU 单独绑定了这个模型。
 */
data class ModelReference(
    val productId: String,
    val productTitle: String,
    val brand: String?,
    val platformLabel: String,
    val variantId: String?,
    /** SKU 规格文本，例如「颜色:黑 / 尺码:M」；商品级关联为 null。 */
    val variantLabel: String?,
    /** 平台侧 SKU ID（可能为空）。 */
    val variantSku: String?,
    /** 该关联是否是所属商品的主展示模型。 */
    val isPrimary: Boolean
) {
    val isVariantLevel: Boolean get() = variantId != null

    /** 关联范围的可读描述：商品级 / SKU 专属。 */
    val scopeLabel: String get() = if (isVariantLevel) "SKU 专属" else "商品级"

    /** 展示用的「品牌 · 平台」组合，缺品牌时只显示平台。 */
    val sourceLabel: String
        get() = brand?.takeIf { it.isNotBlank() }?.let { "$it · $platformLabel" } ?: platformLabel
}

/**
 * 某个模型的引用快照。
 *
 * [references] 为当前全部引用（同一商品可能同时有商品级与 SKU 级两条），
 * [productCount] 去重后的商品数量，用于「被 N 个商品引用」这类提示。
 */
data class ModelUsage(
    val modelId: String,
    val references: List<ModelReference> = emptyList()
) {
    val isReferenced: Boolean get() = references.isNotEmpty()

    val productCount: Int get() = references.map { it.productId }.distinct().size

    /** 被 SKU 单独引用的条数（与商品级引用分开统计，便于弹窗里说明清楚）。 */
    val variantReferenceCount: Int get() = references.count { it.isVariantLevel }

    /** 主展示模型被引用的条数。 */
    val primaryReferenceCount: Int get() = references.count { it.isPrimary }

    companion object {
        fun empty(modelId: String): ModelUsage = ModelUsage(modelId, emptyList())
    }
}

/**
 * 模型库需要的「商品侧」只读 / 解绑端口。
 *
 * 方向刻意设计成 **Commerce 实现、Model 依赖接口**：
 *  · 模型仓库因此可以在自己的删除路径里做引用保护，而不是把保护写在 UI 上；
 *  · 模型层不需要 import 任何 Commerce 类型，也不会反过来获得删除商品的能力。
 */
interface ModelReferenceGateway {

    /** 全库引用计数快照：modelId -> 引用它的商品数量（模型库列表提示用）。 */
    fun observeUsageCounts(): Flow<Map<String, Int>>

    /** 读取某个模型当前的引用明细（每次调用都重新读库，不使用缓存）。 */
    suspend fun referencesOf(modelId: String): List<ModelReference>

    /**
     * 解除所有指向该模型的关联，**只删关联行**：不动商品、SKU、素材，也不动模型。
     *
     * 若被解除的是某商品的主模型，实现方需在同商品的剩余关联中重新选一条主模型，
     * 没有剩余则保持「无主模型」。
     *
     * @return null 表示全部解除成功；非 null 是可直接展示给用户的失败原因。
     */
    suspend fun detachAll(modelId: String): String?
}

/** 未接入 Commerce 时（例如单测里的极简替身）使用的空实现：永远视为没有引用。 */
object EmptyModelReferenceGateway : ModelReferenceGateway {

    override fun observeUsageCounts(): Flow<Map<String, Int>> = flowOf(emptyMap())

    override suspend fun referencesOf(modelId: String): List<ModelReference> = emptyList()

    override suspend fun detachAll(modelId: String): String? = null
}
