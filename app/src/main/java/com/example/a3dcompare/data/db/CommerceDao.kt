package com.example.a3dcompare.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Commerce（商品）数据访问。
 *
 * 约定：
 *  · 插入一律用 [OnConflictStrategy.ABORT]，**不用 REPLACE** ——
 *    REPLACE 的真实语义是「先 DELETE 再 INSERT」，会顺着外键级联把 SKU / 素材 / 关联全删掉；
 *  · 更新用 [Update]（按主键），冲突（如外部商品 ID 重复）时会让调用方收到约束异常，
 *    由仓库层翻译成可读提示；
 *  · 删除商品走 [deleteProductCascade]，显式按「关联 → 素材 → SKU → 商品」顺序清理，
 *    不依赖调用方是否开启了外键约束。
 */
@Dao
interface CommerceDao {

    /* ------------------------------ 商品 ------------------------------ */

    @Query(
        """
        SELECT * FROM products
        WHERE (:platform IS NULL OR platform = :platform)
          AND (
                :query = ''
             OR title LIKE '%' || :query || '%'
             OR brand LIKE '%' || :query || '%'
             OR tags LIKE '%' || :query || '%'
             OR description LIKE '%' || :query || '%'
             OR externalProductId LIKE '%' || :query || '%'
          )
        ORDER BY updatedAt DESC, createdAt DESC
        """
    )
    fun observeProducts(query: String, platform: String?): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    fun observeProductById(id: String): Flow<ProductEntity?>

    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    suspend fun findProductById(id: String): ProductEntity?

    @Query("SELECT * FROM products WHERE platform = :platform AND externalProductId = :externalProductId LIMIT 1")
    suspend fun findProductByExternalId(platform: String, externalProductId: String): ProductEntity?

    @Query("SELECT COUNT(*) FROM products")
    fun observeProductCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertProduct(entity: ProductEntity)

    @Update
    suspend fun updateProduct(entity: ProductEntity)

    @Query("DELETE FROM products WHERE id = :id")
    suspend fun deleteProductRow(id: String)

    /**
     * 删除商品及其从属数据。
     *
     * 只动 commerce 自己的表（含 v4 新增的 `product_parameters`）与关联表；
     * `models` 表与模型文件不在删除路径上。
     */
    @Transaction
    suspend fun deleteProductCascade(id: String) {
        deleteRelationsByProduct(id)
        deleteAssetsByProduct(id)
        deleteVariantsByProduct(id)
        deleteParametersByProduct(id)
        deleteProductRow(id)
    }

    /* ------------------------------- SKU ------------------------------ */

    @Query("SELECT * FROM product_variants WHERE productId = :productId ORDER BY createdAt ASC")
    fun observeVariants(productId: String): Flow<List<ProductVariantEntity>>

    @Query("SELECT * FROM product_variants WHERE productId = :productId ORDER BY createdAt ASC")
    suspend fun listVariants(productId: String): List<ProductVariantEntity>

    @Query("SELECT * FROM product_variants WHERE id = :id LIMIT 1")
    suspend fun findVariantById(id: String): ProductVariantEntity?

    @Query("SELECT * FROM product_variants WHERE productId = :productId AND externalSkuId = :externalSkuId LIMIT 1")
    suspend fun findVariantBySku(productId: String, externalSkuId: String): ProductVariantEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVariant(entity: ProductVariantEntity)

    @Update
    suspend fun updateVariant(entity: ProductVariantEntity)

    @Query("DELETE FROM product_variants WHERE id = :id")
    suspend fun deleteVariantById(id: String)

    @Query("DELETE FROM product_variants WHERE productId = :productId")
    suspend fun deleteVariantsByProduct(productId: String)

    /** SKU 被删除时把素材退回商品级，避免图片跟着消失。 */
    @Query("UPDATE product_assets SET variantId = NULL WHERE variantId = :variantId")
    suspend fun detachAssetsFromVariant(variantId: String)

    /* ------------------------------- 素材 ----------------------------- */

    @Query("SELECT * FROM product_assets WHERE productId = :productId ORDER BY createdAt ASC")
    fun observeAssets(productId: String): Flow<List<ProductAssetEntity>>

    @Query("SELECT * FROM product_assets WHERE productId = :productId ORDER BY createdAt ASC")
    suspend fun listAssets(productId: String): List<ProductAssetEntity>

    /**
     * 所有商品指定类型的本地素材（列表页一次查询拿到整屏缩略图）。
     *
     * 只取 localPath 非空的：远端 URL 的图片加载不在本轮范围内。
     */
    @Query(
        """
        SELECT * FROM product_assets
        WHERE assetType = :assetType AND localPath IS NOT NULL AND localPath != ''
        ORDER BY createdAt ASC
        """
    )
    fun observeAssetsOfType(assetType: String): Flow<List<ProductAssetEntity>>

    @Query("SELECT * FROM product_assets WHERE id = :id LIMIT 1")
    suspend fun findAssetById(id: String): ProductAssetEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAsset(entity: ProductAssetEntity)

    @Query("DELETE FROM product_assets WHERE id = :id")
    suspend fun deleteAssetById(id: String)

    @Query("DELETE FROM product_assets WHERE productId = :productId")
    suspend fun deleteAssetsByProduct(productId: String)

    /* --------------------------- 标准参数 ---------------------------- */

    @Query("SELECT * FROM product_parameters WHERE productId = :productId ORDER BY parameterId ASC")
    fun observeParameters(productId: String): Flow<List<ProductParameterEntity>>

    @Query("SELECT * FROM product_parameters WHERE productId = :productId ORDER BY parameterId ASC")
    suspend fun listParameters(productId: String): List<ProductParameterEntity>

    @Query(
        "SELECT * FROM product_parameters WHERE productId = :productId AND parameterId = :parameterId LIMIT 1"
    )
    suspend fun findParameter(productId: String, parameterId: String): ProductParameterEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertParameter(entity: ProductParameterEntity)

    @Update
    suspend fun updateParameter(entity: ProductParameterEntity)

    @Query("DELETE FROM product_parameters WHERE productId = :productId AND parameterId = :parameterId")
    suspend fun deleteParameter(productId: String, parameterId: String)

    @Query("DELETE FROM product_parameters WHERE productId = :productId")
    suspend fun deleteParametersByProduct(productId: String)

    /* ---------------------------- 商品↔模型 ---------------------------- */

    @Query("SELECT * FROM product_model_relations WHERE productId = :productId ORDER BY isPrimary DESC, createdAt ASC")
    fun observeRelations(productId: String): Flow<List<ProductModelRelationEntity>>

    @Query("SELECT * FROM product_model_relations WHERE productId = :productId ORDER BY isPrimary DESC, createdAt ASC")
    suspend fun listRelations(productId: String): List<ProductModelRelationEntity>

    @Query(
        "SELECT * FROM product_model_relations WHERE productId = :productId AND modelId = :modelId AND variantId = :variantId LIMIT 1"
    )
    suspend fun findRelation(productId: String, modelId: String, variantId: String): ProductModelRelationEntity?

    /** 商品详情用的联表查询：直接拿到模型实体，交给上层映射成领域模型。 */
    @Query(
        """
        SELECT models.* FROM models
        INNER JOIN product_model_relations ON product_model_relations.modelId = models.id
        WHERE product_model_relations.productId = :productId
        ORDER BY product_model_relations.isPrimary DESC, product_model_relations.createdAt ASC
        """
    )
    fun observeModelsForProduct(productId: String): Flow<List<ModelEntity>>

    /** 反查：某个模型被哪些商品引用（用于删除模型前的提示，以及商品列表聚合）。 */
    @Query(
        """
        SELECT products.* FROM products
        INNER JOIN product_model_relations ON product_model_relations.productId = products.id
        WHERE product_model_relations.modelId = :modelId
        ORDER BY products.updatedAt DESC
        """
    )
    fun observeProductsForModel(modelId: String): Flow<List<ProductEntity>>

    @Query("SELECT COUNT(*) FROM product_model_relations WHERE modelId = :modelId")
    suspend fun countRelationsForModel(modelId: String): Int

    @Query("SELECT COUNT(*) FROM product_model_relations WHERE modelId = :modelId")
    fun observeRelationCountForModel(modelId: String): Flow<Int>

    /**
     * 删除模型前的引用明细（商品级 + SKU 级都包含），一次查询拿齐展示字段。
     *
     * 用 LEFT JOIN 取 SKU：商品级关联的 `variantId` 是空串哨兵值，join 不到任何行，
     * 于是 SKU 相关列自然为 null，不需要额外的分支查询。
     */
    @Query(
        """
        SELECT r.productId AS productId,
               p.title AS productTitle,
               p.brand AS brand,
               p.platform AS platform,
               r.variantId AS variantId,
               v.externalSkuId AS variantSku,
               v.attributes AS variantAttributes,
               r.isPrimary AS isPrimary
        FROM product_model_relations AS r
        INNER JOIN products AS p ON p.id = r.productId
        LEFT JOIN product_variants AS v ON v.id = r.variantId
        WHERE r.modelId = :modelId
        ORDER BY p.updatedAt DESC, r.createdAt ASC
        """
    )
    suspend fun listReferencesForModel(modelId: String): List<ModelReferenceRow>

    /** 全库引用计数（模型库列表提示用）：每个模型被多少个**商品**引用。 */
    @Query(
        """
        SELECT modelId AS modelId, COUNT(DISTINCT productId) AS productCount
        FROM product_model_relations
        GROUP BY modelId
        """
    )
    fun observeReferenceCounts(): Flow<List<ModelReferenceCountRow>>

    @Query("SELECT DISTINCT productId FROM product_model_relations WHERE modelId = :modelId")
    suspend fun listProductIdsForModel(modelId: String): List<String>

    @Query("DELETE FROM product_model_relations WHERE modelId = :modelId")
    suspend fun deleteRelationsForModel(modelId: String)

    @Query(
        "SELECT * FROM product_model_relations WHERE productId = :productId " +
            "ORDER BY isPrimary DESC, createdAt ASC LIMIT 1"
    )
    suspend fun firstRelationOf(productId: String): ProductModelRelationEntity?

    @Query(
        "SELECT COUNT(*) FROM product_model_relations " +
            "WHERE productId = :productId AND modelId = :modelId AND isPrimary = 1"
    )
    suspend fun countPrimaryRelations(productId: String, modelId: String): Int

    /**
     * 解除指向某个模型的全部关联（删除模型专用）。
     *
     * 只删 `product_model_relations`，并处理主模型接位：
     *  · 若某商品的主模型正好是被解除的这个，按创建时间选同商品剩余关联中的第一条重新设为主模型；
     *  · 没有剩余关联时保持「无主模型」（不凭空创建关联，也不把别的模型改成主模型）。
     * 整个流程在一个事务里，调用方要么看到全部解除，要么看到全部未变。
     */
    @Transaction
    suspend fun detachAllForModel(modelId: String): Int {
        val productIds = listProductIdsForModel(modelId)
        if (productIds.isEmpty()) {
            return 0
        }
        val productsLosingPrimary = productIds.filter { productId ->
            countPrimaryRelations(productId, modelId) > 0
        }

        deleteRelationsForModel(modelId)

        productsLosingPrimary.forEach { productId ->
            val next = firstRelationOf(productId) ?: return@forEach
            clearPrimaryFlags(productId)
            markPrimary(next.id)
        }
        return productIds.size
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRelation(entity: ProductModelRelationEntity)

    @Query("UPDATE product_model_relations SET isPrimary = 0 WHERE productId = :productId")
    suspend fun clearPrimaryFlags(productId: String)

    /** 把某一条已存在的关联设为主模型（先 clear 其它，由仓库层负责）。 */
    @Query("UPDATE product_model_relations SET isPrimary = 1 WHERE id = :relationId")
    suspend fun markPrimary(relationId: String)

    @Query(
        "DELETE FROM product_model_relations WHERE productId = :productId AND modelId = :modelId AND variantId = :variantId"
    )
    suspend fun deleteRelation(productId: String, modelId: String, variantId: String)

    @Query("DELETE FROM product_model_relations WHERE productId = :productId")
    suspend fun deleteRelationsByProduct(productId: String)

    /** SKU 被删除时清理它的专属模型关联（不动物级关联，也不动模型）。 */
    @Query("DELETE FROM product_model_relations WHERE productId = :productId AND variantId = :variantId")
    suspend fun deleteRelationsForVariant(productId: String, variantId: String)
}
