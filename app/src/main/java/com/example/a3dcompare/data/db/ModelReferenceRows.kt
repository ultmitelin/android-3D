package com.example.a3dcompare.data.db

/**
 * 「某个模型被谁引用」的联表投影。
 *
 * 一次查询就拿到展示所需的全部字段（商品标题 / 品牌 / 平台 + SKU 规格），
 * 避免为了弹窗里的每一行再发一次查询（N+1）。
 */
data class ModelReferenceRow(
    val productId: String,
    val productTitle: String,
    val brand: String?,
    val platform: String,
    /** 空串 = 商品级关联；非空 = 该 SKU 专属。 */
    val variantId: String,
    /** 平台侧 SKU ID，商品级关联时为 null。 */
    val variantSku: String?,
    /** SKU 规格的 JSON 文本，商品级关联时为 null。 */
    val variantAttributes: String?,
    val isPrimary: Boolean
)

/** 模型库列表的引用计数投影：modelId -> 引用它的商品数量（已按商品去重）。 */
data class ModelReferenceCountRow(
    val modelId: String,
    val productCount: Int
)
