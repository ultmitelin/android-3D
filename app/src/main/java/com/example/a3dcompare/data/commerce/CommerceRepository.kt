package com.example.a3dcompare.data.commerce

import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelReference
import kotlinx.coroutines.flow.Flow

/**
 * 模型库只读端口。
 *
 * Commerce 只需要「确认这个模型存在」和「展示它的名字」，不需要写权限——
 * 用最小的 fun interface 表达，避免把整个 [com.example.a3dcompare.data.model.ModelRepository]
 * 拖进 Commerce 层（那会让人误以为商品能删模型）。
 */
fun interface CommerceModelGateway {
    suspend fun findModel(modelId: String): ModelRecord?
}

/**
 * 商品仓库：Commerce 域的唯一入口。
 *
 * 不变量（任何实现都必须满足）：
 *  1. 商品 / SKU / 素材的删除只影响 commerce 自己的四张表；
 *  2. 模型记录与模型文件由 ModelRepository 独占管理，这里只会删「关联行」；
 *  3. 价格一律是最小货币单位的整数；
 *  4. 非法输入返回 [CommerceResult.Failure] 的可读文案，不向上抛数据库异常。
 */
interface CommerceRepository {

    /**
     * 商品列表 / 搜索。
     *
     * @param query 匹配标题、品牌、标签、描述、平台商品 ID；空串表示不过滤
     * @param platform null 表示全部平台
     */
    fun observeProducts(query: String = "", platform: CommercePlatform? = null): Flow<List<Product>>

    /** 商品详情聚合；商品不存在时发出 null。 */
    fun observeProductDetail(productId: String): Flow<ProductDetail?>

    /**
     * 列表页用的主图索引：商品 ID -> 本地图片路径。
     *
     * 只包含已导入到本地的图片（远端 URL 不参与），避免列表滚动时发起网络请求。
     */
    fun observePrimaryImagePaths(): Flow<Map<String, String>>

    /** 反查：某个模型被哪些商品引用。 */
    fun observeProductsForModel(modelId: String): Flow<List<Product>>

    /** 某个模型被多少个商品关联（删除模型前提示用）。 */
    fun observeLinkedModelCount(modelId: String): Flow<Int>

    /**
     * 删除模型前的引用明细：区分商品级关联与 SKU 专属关联，并带主模型标记。
     *
     * 与 [observeProductsForModel] 的区别：那里只回答「哪几个商品」，
     * 这里回答「哪件商品的哪条关联」，后者才能既不误删其它 SKU、又能准确提示用户。
     */
    suspend fun listModelReferences(modelId: String): List<ModelReference>

    /** 「modelId -> 引用它的商品数量」快照（模型库列表的「被 N 个商品引用」）。 */
    fun observeModelUsageCounts(): Flow<Map<String, Int>>

    suspend fun getProduct(productId: String): Product?

    suspend fun isModelReferenced(modelId: String): Boolean

    suspend fun createProduct(draft: ProductDraft): CommerceResult<Product>

    suspend fun updateProduct(productId: String, draft: ProductDraft): CommerceResult<Product>

    /** 删除商品（连带 SKU / 素材 / 关联行）；**不动**模型记录与文件。 */
    suspend fun deleteProduct(productId: String): Boolean

    suspend fun addVariant(productId: String, draft: ProductVariantDraft): CommerceResult<ProductVariant>

    suspend fun updateVariant(variantId: String, draft: ProductVariantDraft): CommerceResult<ProductVariant>

    suspend fun deleteVariant(variantId: String): Boolean

    suspend fun addAsset(productId: String, draft: ProductAssetDraft): CommerceResult<ProductAsset>

    suspend fun deleteAsset(assetId: String): Boolean

    /**
     * 关联模型到商品。
     *
     * @param variantId null 表示商品级关联，非 null 时必须是该商品下的 SKU
     * @param isPrimary 设为 true 时会把该商品其它关联降级（每个商品最多一个主模型）
     */
    suspend fun linkModel(
        productId: String,
        modelId: String,
        variantId: String? = null,
        isPrimary: Boolean = false
    ): CommerceResult<ProductModelLink>

    /* ---------------------------- 标准参数 ---------------------------- */

    /**
     * 读取商品显式填写的标准参数。
     *
     * 与 SKU 原始属性（[ProductVariant.attributes]）是两套数据：这里返回的永远
     * 只有用户**主动填写**过的值，系统不会把原始属性自动搬进来。
     */
    suspend fun listProductParameters(productId: String): List<ProductParameter>

    /**
     * 写入 / 更新一个标准参数。
     *
     * 校验：商品必须存在、商品必须选了类别、参数必须属于该类别、取值必须非空。
     * 取值会按参数定义做一次标准化（g↔kg / mm↔cm），原始文本 [ProductParameter.rawValue]
     * 原样保留，标准化结果单独存放在 [ProductParameter.numericValue] / [ProductParameter.unit]。
     * 标准化失败不算错误（只存原文，数值列留空），以便用户仍能保留原始描述。
     */
    suspend fun setProductParameter(
        productId: String,
        parameterId: String,
        rawValue: String
    ): CommerceResult<ProductParameter>

    /** 删除一个标准参数；返回 false 表示本来就没有。 */
    suspend fun clearProductParameter(productId: String, parameterId: String): Boolean

    /** 解除关联；返回 false 表示本来就没有这条关联。 */
    suspend fun unlinkModel(productId: String, modelId: String, variantId: String? = null): Boolean

    /**
     * 解除**所有**指向该模型的关联（删除模型专用，只删关联行）。
     *
     * 与 [unlinkModel] 的区别：这是面向「删除模型」的服务端操作——
     *  · 自己在事务里重新读关联，不用调用方可能已经过期的快照；
     *  · 商品主模型被解除时，自动在同商品的剩余关联中按创建时间补选一条；没有剩余则不补；
     *  · 商品级与 SKU 级关联分开处理，绝不会连带影响其它 SKU；
     *  · 不删除商品 / SKU / 素材 / 模型，只动 `product_model_relations`。
     *
     * @return Success(解除涉及到商品数)；失败时不保证部分回滚以外的任何清理。
     */
    suspend fun detachModel(modelId: String): CommerceResult<Int>

    /**
     * 把已有关联设为该商品的主展示模型（其余自动降级）。
     *
     * 与 [linkModel] 的区别：这里要求关联已存在，不会新建关联，也不会触碰模型文件。
     */
    suspend fun setPrimaryModel(productId: String, modelId: String, variantId: String? = null): Boolean
}
