package com.example.a3dcompare.data.commerce

import com.example.a3dcompare.data.db.CommerceDao
import com.example.a3dcompare.data.db.ModelEntity
import com.example.a3dcompare.data.db.ModelReferenceCountRow
import com.example.a3dcompare.data.db.ModelReferenceRow
import com.example.a3dcompare.data.db.ProductAssetEntity
import com.example.a3dcompare.data.db.ProductEntity
import com.example.a3dcompare.data.db.ProductModelRelationEntity
import com.example.a3dcompare.data.db.ProductParameterEntity
import com.example.a3dcompare.data.db.ProductVariantEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * 内存版 [CommerceDao]，用于在 JVM 上验证仓库逻辑（不需要 Robolectric / 真实 SQLite）。
 *
 * 刻意复刻真实 DAO 的关键语义：
 *  · 唯一约束：平台商品 ID、商品+SKU ID、商品+模型+SKU 重复时抛异常（仓库要把它翻译成人话）；
 *  · 删除级联：[deleteProductCascade] 由接口默认实现驱动，这里只实现单表删除；
 *  · 只读表：`models` 只有查询方法，测试里可以断言商品删除后模型记录一条不少。
 */
class FakeCommerceDao : CommerceDao {

    val products = LinkedHashMap<String, ProductEntity>()
    val variants = LinkedHashMap<String, ProductVariantEntity>()
    val assets = LinkedHashMap<String, ProductAssetEntity>()
    val relations = LinkedHashMap<String, ProductModelRelationEntity>()
    val models = LinkedHashMap<String, ModelEntity>()
    val parameters = LinkedHashMap<String, ProductParameterEntity>()

    private val revision = MutableStateFlow(0L)

    private fun bump() {
        revision.update { it + 1 }
    }

    private fun <T> observe(transform: () -> T): Flow<T> =
        revision.map { transform() }.distinctUntilChanged()

    /* ------------------------------ 商品 ------------------------------ */

    override fun observeProducts(query: String, platform: String?): Flow<List<ProductEntity>> = observe {
        products.values
            .filter { it.matches(query) && (platform == null || it.platform == platform) }
            .sortedWith(compareByDescending<ProductEntity> { it.updatedAt }.thenByDescending { it.createdAt })
    }

    override fun observeProductById(id: String): Flow<ProductEntity?> = observe { products[id] }

    override suspend fun findProductById(id: String): ProductEntity? = products[id]

    override suspend fun findProductByExternalId(
        platform: String,
        externalProductId: String
    ): ProductEntity? = products.values.firstOrNull {
        it.platform == platform && it.externalProductId == externalProductId
    }

    override fun observeProductCount(): Flow<Int> = observe { products.size }

    override suspend fun insertProduct(entity: ProductEntity) {
        require(!products.containsKey(entity.id)) { "UNIQUE constraint failed: products.id" }
        val duplicated = products.values.any {
            it.platform == entity.platform &&
                it.externalProductId != null &&
                it.externalProductId == entity.externalProductId
        }
        require(!duplicated) { "UNIQUE constraint failed: index_products_platform_externalProductId" }
        products[entity.id] = entity
        bump()
    }

    override suspend fun updateProduct(entity: ProductEntity) {
        require(products.containsKey(entity.id)) { "商品不存在" }
        products[entity.id] = entity
        bump()
    }

    override suspend fun deleteProductRow(id: String) {
        products.remove(id)
        bump()
    }

    /* ------------------------------- SKU ------------------------------ */

    override fun observeVariants(productId: String): Flow<List<ProductVariantEntity>> = observe {
        variants.values.filter { it.productId == productId }.sortedBy { it.createdAt }
    }

    override suspend fun listVariants(productId: String): List<ProductVariantEntity> =
        variants.values.filter { it.productId == productId }.sortedBy { it.createdAt }

    override suspend fun findVariantById(id: String): ProductVariantEntity? = variants[id]

    override suspend fun findVariantBySku(
        productId: String,
        externalSkuId: String
    ): ProductVariantEntity? = variants.values.firstOrNull {
        it.productId == productId && it.externalSkuId == externalSkuId
    }

    override suspend fun insertVariant(entity: ProductVariantEntity) {
        val duplicated = variants.values.any {
            it.productId == entity.productId &&
                it.externalSkuId != null &&
                it.externalSkuId == entity.externalSkuId
        }
        require(!duplicated) { "UNIQUE constraint failed: product_variants" }
        variants[entity.id] = entity
        bump()
    }

    override suspend fun updateVariant(entity: ProductVariantEntity) {
        require(variants.containsKey(entity.id)) { "SKU 不存在" }
        variants[entity.id] = entity
        bump()
    }

    override suspend fun deleteVariantById(id: String) {
        variants.remove(id)
        bump()
    }

    override suspend fun deleteVariantsByProduct(productId: String) {
        variants.values.filter { it.productId == productId }.forEach { variants.remove(it.id) }
        bump()
    }

    override suspend fun detachAssetsFromVariant(variantId: String) {
        assets.values.filter { it.variantId == variantId }.forEach { assets[it.id] = it.copy(variantId = null) }
        bump()
    }

    /* ------------------------------- 素材 ----------------------------- */

    override fun observeAssets(productId: String): Flow<List<ProductAssetEntity>> = observe {
        assets.values.filter { it.productId == productId }.sortedBy { it.createdAt }
    }

    override suspend fun listAssets(productId: String): List<ProductAssetEntity> =
        assets.values.filter { it.productId == productId }.sortedBy { it.createdAt }

    override fun observeAssetsOfType(assetType: String): Flow<List<ProductAssetEntity>> = observe {
        assets.values
            .filter { it.assetType == assetType && !it.localPath.isNullOrBlank() }
            .sortedBy { it.createdAt }
    }

    override suspend fun findAssetById(id: String): ProductAssetEntity? = assets[id]

    override suspend fun insertAsset(entity: ProductAssetEntity) {
        assets[entity.id] = entity
        bump()
    }

    override suspend fun deleteAssetById(id: String) {
        assets.remove(id)
        bump()
    }

    override suspend fun deleteAssetsByProduct(productId: String) {
        assets.values.filter { it.productId == productId }.forEach { assets.remove(it.id) }
        bump()
    }

    /* --------------------------- 标准参数 ---------------------------- */

    override fun observeParameters(productId: String): Flow<List<ProductParameterEntity>> = observe {
        parameters.values.filter { it.productId == productId }.sortedBy { it.parameterId }
    }

    override suspend fun listParameters(productId: String): List<ProductParameterEntity> =
        parameters.values.filter { it.productId == productId }.sortedBy { it.parameterId }

    override suspend fun findParameter(
        productId: String,
        parameterId: String
    ): ProductParameterEntity? = parameters.values.firstOrNull {
        it.productId == productId && it.parameterId == parameterId
    }

    override suspend fun insertParameter(entity: ProductParameterEntity) {
        val duplicated = parameters.values.any {
            it.productId == entity.productId && it.parameterId == entity.parameterId
        }
        require(!duplicated) { "UNIQUE constraint failed: product_parameters" }
        parameters[entity.id] = entity
        bump()
    }

    override suspend fun updateParameter(entity: ProductParameterEntity) {
        require(parameters.containsKey(entity.id)) { "标准参数不存在" }
        parameters[entity.id] = entity
        bump()
    }

    override suspend fun deleteParameter(productId: String, parameterId: String) {
        parameters.values
            .filter { it.productId == productId && it.parameterId == parameterId }
            .forEach { parameters.remove(it.id) }
        bump()
    }

    override suspend fun deleteParametersByProduct(productId: String) {
        parameters.values.filter { it.productId == productId }.forEach { parameters.remove(it.id) }
        bump()
    }

    /* ---------------------------- 商品↔模型 ---------------------------- */

    override fun observeRelations(productId: String): Flow<List<ProductModelRelationEntity>> = observe {
        relations.values.filter { it.productId == productId }
            .sortedWith(compareByDescending<ProductModelRelationEntity> { it.isPrimary }.thenBy { it.createdAt })
    }

    override suspend fun listRelations(productId: String): List<ProductModelRelationEntity> =
        relations.values.filter { it.productId == productId }

    override suspend fun findRelation(
        productId: String,
        modelId: String,
        variantId: String
    ): ProductModelRelationEntity? = relations.values.firstOrNull {
        it.productId == productId && it.modelId == modelId && it.variantId == variantId
    }

    override fun observeModelsForProduct(productId: String): Flow<List<ModelEntity>> = observe {
        relations.values.filter { it.productId == productId }
            .mapNotNull { models[it.modelId] }
    }

    override fun observeProductsForModel(modelId: String): Flow<List<ProductEntity>> = observe {
        relations.values.filter { it.modelId == modelId }.mapNotNull { products[it.productId] }.distinct()
    }

    override suspend fun countRelationsForModel(modelId: String): Int =
        relations.values.count { it.modelId == modelId }

    override fun observeRelationCountForModel(modelId: String): Flow<Int> = observe {
        relations.values.count { it.modelId == modelId }
    }

    override suspend fun listReferencesForModel(modelId: String): List<ModelReferenceRow> =
        relations.values
            .filter { it.modelId == modelId }
            .mapNotNull { relation ->
                val product = products[relation.productId] ?: return@mapNotNull null
                val variant = variants[relation.variantId]
                ModelReferenceRow(
                    productId = product.id,
                    productTitle = product.title,
                    brand = product.brand,
                    platform = product.platform,
                    variantId = relation.variantId,
                    variantSku = variant?.externalSkuId,
                    variantAttributes = variant?.attributes,
                    isPrimary = relation.isPrimary
                )
            }
            .sortedByDescending { it.productTitle }

    override fun observeReferenceCounts(): Flow<List<ModelReferenceCountRow>> = observe {
        relations.values
            .groupBy { it.modelId }
            .map { (modelId, rows) ->
                ModelReferenceCountRow(
                    modelId = modelId,
                    productCount = rows.map { it.productId }.distinct().size
                )
            }
    }

    override suspend fun listProductIdsForModel(modelId: String): List<String> =
        relations.values.filter { it.modelId == modelId }.map { it.productId }.distinct()

    override suspend fun deleteRelationsForModel(modelId: String) {
        relations.values.filter { it.modelId == modelId }.forEach { relations.remove(it.id) }
        bump()
    }

    override suspend fun firstRelationOf(productId: String): ProductModelRelationEntity? =
        relations.values
            .filter { it.productId == productId }
            .sortedWith(compareByDescending<ProductModelRelationEntity> { it.isPrimary }.thenBy { it.createdAt })
            .firstOrNull()

    override suspend fun countPrimaryRelations(productId: String, modelId: String): Int =
        relations.values.count { it.productId == productId && it.modelId == modelId && it.isPrimary }

    override suspend fun insertRelation(entity: ProductModelRelationEntity) {
        val duplicated = relations.values.any {
            it.productId == entity.productId &&
                it.modelId == entity.modelId &&
                it.variantId == entity.variantId
        }
        require(!duplicated) { "UNIQUE constraint failed: product_model_relations" }
        relations[entity.id] = entity
        bump()
    }

    override suspend fun clearPrimaryFlags(productId: String) {
        relations.values.filter { it.productId == productId && it.isPrimary }
            .forEach { relations[it.id] = it.copy(isPrimary = false) }
        bump()
    }

    override suspend fun markPrimary(relationId: String) {
        val existing = relations[relationId] ?: error("relation 不存在")
        relations[relationId] = existing.copy(isPrimary = true)
        bump()
    }

    override suspend fun deleteRelation(productId: String, modelId: String, variantId: String) {
        relations.values
            .filter { it.productId == productId && it.modelId == modelId && it.variantId == variantId }
            .forEach { relations.remove(it.id) }
        bump()
    }

    override suspend fun deleteRelationsByProduct(productId: String) {
        relations.values.filter { it.productId == productId }.forEach { relations.remove(it.id) }
        bump()
    }

    override suspend fun deleteRelationsForVariant(productId: String, variantId: String) {
        relations.values.filter { it.productId == productId && it.variantId == variantId }
            .forEach { relations.remove(it.id) }
        bump()
    }

    /* ------------------------------------------------------------------ */

    private fun ProductEntity.matches(query: String): Boolean {
        if (query.isBlank()) return true
        val needle = query.trim()
        return listOfNotNull(title, brand, tags, description, externalProductId).any {
            it.contains(needle, ignoreCase = true)
        }
    }
}
