package com.example.a3dcompare.data.commerce

import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.db.CommerceDao
import com.example.a3dcompare.data.db.ProductAssetEntity
import com.example.a3dcompare.data.db.ProductEntity
import com.example.a3dcompare.data.commerce.catalog.AttributeNormalizer
import com.example.a3dcompare.data.commerce.catalog.CategoryRegistry
import com.example.a3dcompare.data.commerce.catalog.CategorySelection
import com.example.a3dcompare.data.commerce.catalog.ComparableValue
import com.example.a3dcompare.data.db.ModelReferenceRow
import com.example.a3dcompare.data.db.ProductModelRelationEntity
import com.example.a3dcompare.data.db.ProductParameterEntity
import com.example.a3dcompare.data.db.ProductVariantEntity
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelReference
import com.example.a3dcompare.data.model.toRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * [CommerceRepository] 的默认实现。
 *
 * 与 [com.example.a3dcompare.data.model.DefaultModelRepository] 的分工：
 *  · 那个仓库独占「模型记录 + 模型文件」的一致性；
 *  · 这个仓库只管商品侧的元数据与关联行，**从不接触 filesDir**，
 *    所以删除商品在物理上不可能删掉模型文件；
 *  · 需要确认模型是否存在时，通过 [CommerceModelGateway] 只读地问模型库。
 */
class DefaultCommerceRepository(
    private val dao: CommerceDao,
    private val modelGateway: CommerceModelGateway,
    private val dispatchers: AppDispatchers,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() }
) : CommerceRepository {

    /* ------------------------------ 查询 ------------------------------ */

    override fun observeProducts(query: String, platform: CommercePlatform?): Flow<List<Product>> =
        dao.observeProducts(query.trim(), platform?.name)
            .map { list -> list.map { it.toDomain() } }

    override fun observeProductDetail(productId: String): Flow<ProductDetail?> = combine(
        dao.observeProductById(productId),
        // 5 张从属表先合成一份不可变快照，再与商品本体合并（combine 最多 5 个参数，这里嵌套一层）
        combine(
            dao.observeVariants(productId),
            dao.observeAssets(productId),
            dao.observeRelations(productId),
            dao.observeModelsForProduct(productId),
            dao.observeParameters(productId)
        ) { variants, assets, relations, models, parameters ->
            ProductDetailParts(
                variants = variants.map(ProductVariantEntity::toDomain),
                assets = assets.map(ProductAssetEntity::toDomain),
                links = relations.map(ProductModelRelationEntity::toDomain),
                models = models.map { entity -> entity.toRecord() },
                parameters = parameters.map(ProductParameterEntity::toDomain)
            )
        }
    ) { product, parts ->
        product?.let {
            ProductDetail(
                product = it.toDomain(),
                variants = parts.variants,
                assets = parts.assets,
                links = parts.links,
                models = parts.models,
                parameters = parts.parameters
            )
        }
    }

    override fun observeProductsForModel(modelId: String): Flow<List<Product>> =
        dao.observeProductsForModel(modelId).map { list -> list.map { it.toDomain() } }

    /**
     * 列表页主图索引：同一商品有多张主图时取最早导入的那张（sortBy createdAt 后 first()）。
     */
    override fun observePrimaryImagePaths(): Flow<Map<String, String>> =
        dao.observeAssetsOfType(ProductAssetType.MAIN_IMAGE.name).map { assets ->
            val result = mutableMapOf<String, String>()
            assets.forEach { asset ->
                val path = asset.localPath?.takeIf { it.isNotBlank() } ?: return@forEach
                result.putIfAbsent(asset.productId, path)
            }
            result
        }

    override fun observeLinkedModelCount(modelId: String): Flow<Int> =
        dao.observeRelationCountForModel(modelId)

    override suspend fun listModelReferences(modelId: String): List<ModelReference> =
        withContext(dispatchers.io) {
            dao.listReferencesForModel(modelId).map { it.toModelReference() }
        }

    override fun observeModelUsageCounts(): Flow<Map<String, Int>> =
        dao.observeReferenceCounts().map { rows ->
            rows.associate { it.modelId to it.productCount }
        }

    override suspend fun getProduct(productId: String): Product? = withContext(dispatchers.io) {
        dao.findProductById(productId)?.toDomain()
    }

    override suspend fun isModelReferenced(modelId: String): Boolean = withContext(dispatchers.io) {
        dao.countRelationsForModel(modelId) > 0
    }

    /* ------------------------------ 商品 ------------------------------ */

    override suspend fun createProduct(draft: ProductDraft): CommerceResult<Product> =
        withContext(dispatchers.io) {
            CommerceRules.validate(draft)?.let { return@withContext CommerceResult.Failure(it) }

            val externalId = CommerceRules.normalizeExternalId(draft.externalProductId)
            if (externalId != null) {
                val conflict = dao.findProductByExternalId(draft.platform.name, externalId)
                if (conflict != null) {
                    return@withContext CommerceResult.Failure("该平台下已存在相同外部商品 ID 的商品")
                }
            }

            val now = clock()
            val entity = draft.toEntity(id = idGenerator(), createdAt = now, updatedAt = now)
            runCatching { dao.insertProduct(entity) }
                .mapCatching { entity.toDomain() }
                .fold(
                    onSuccess = { CommerceResult.Success(it) },
                    onFailure = { CommerceResult.Failure(saveFailureMessage(it)) }
                )
        }

    override suspend fun updateProduct(productId: String, draft: ProductDraft): CommerceResult<Product> =
        withContext(dispatchers.io) {
            CommerceRules.validate(draft)?.let { return@withContext CommerceResult.Failure(it) }

            val existing = dao.findProductById(productId)
                ?: return@withContext CommerceResult.Failure("商品不存在，可能已被删除")

            val externalId = CommerceRules.normalizeExternalId(draft.externalProductId)
            if (externalId != null) {
                val conflict = dao.findProductByExternalId(draft.platform.name, externalId)
                if (conflict != null && conflict.id != productId) {
                    return@withContext CommerceResult.Failure("该平台下已存在相同外部商品 ID 的商品")
                }
            }

            val entity = draft.toEntity(
                id = existing.id,
                createdAt = existing.createdAt,
                updatedAt = clock()
            )
            runCatching { dao.updateProduct(entity) }
                .mapCatching { entity.toDomain() }
                .fold(
                    onSuccess = { CommerceResult.Success(it) },
                    onFailure = { CommerceResult.Failure(saveFailureMessage(it)) }
                )
        }

    /**
     * 删除商品。
     *
     * 只删 commerce 侧数据：关联行、素材、SKU、商品。模型记录与模型二进制不在这里，
     * 因此「商品删除导致模型文件丢失」在实现层面不可能发生。
     */
    override suspend fun deleteProduct(productId: String): Boolean = withContext(dispatchers.io) {
        val existing = dao.findProductById(productId) ?: return@withContext true
        runCatching { dao.deleteProductCascade(existing.id) }.isSuccess
    }

    /* ------------------------------- SKU ------------------------------ */

    override suspend fun addVariant(
        productId: String,
        draft: ProductVariantDraft
    ): CommerceResult<ProductVariant> = withContext(dispatchers.io) {
        CommerceRules.validate(draft)?.let { return@withContext CommerceResult.Failure(it) }
        if (dao.findProductById(productId) == null) {
            return@withContext CommerceResult.Failure("商品不存在，可能已被删除")
        }

        val sku = CommerceRules.normalizeExternalId(draft.externalSkuId)
        if (sku != null && dao.findVariantBySku(productId, sku) != null) {
            return@withContext CommerceResult.Failure("该商品下已存在相同 SKU ID")
        }

        val now = clock()
        val entity = ProductVariantEntity(
            id = idGenerator(),
            productId = productId,
            externalSkuId = sku,
            attributes = ProductAttributes.encode(draft.attributes),
            priceMinor = draft.priceMinor,
            stockStatus = draft.stockStatus.name,
            createdAt = now,
            updatedAt = now
        )
        runCatching { dao.insertVariant(entity) }
            .mapCatching { entity.toDomain() }
            .fold(
                onSuccess = { CommerceResult.Success(it) },
                onFailure = { CommerceResult.Failure(saveFailureMessage(it)) }
            )
    }

    override suspend fun updateVariant(
        variantId: String,
        draft: ProductVariantDraft
    ): CommerceResult<ProductVariant> = withContext(dispatchers.io) {
        CommerceRules.validate(draft)?.let { return@withContext CommerceResult.Failure(it) }

        val existing = dao.findVariantById(variantId)
            ?: return@withContext CommerceResult.Failure("SKU 不存在，可能已被删除")

        val sku = CommerceRules.normalizeExternalId(draft.externalSkuId)
        if (sku != null) {
            val conflict = dao.findVariantBySku(existing.productId, sku)
            if (conflict != null && conflict.id != variantId) {
                return@withContext CommerceResult.Failure("该商品下已存在相同 SKU ID")
            }
        }

        val entity = existing.copy(
            externalSkuId = sku,
            attributes = ProductAttributes.encode(draft.attributes),
            priceMinor = draft.priceMinor,
            stockStatus = draft.stockStatus.name,
            updatedAt = clock()
        )
        runCatching { dao.updateVariant(entity) }
            .mapCatching { entity.toDomain() }
            .fold(
                onSuccess = { CommerceResult.Success(it) },
                onFailure = { CommerceResult.Failure(saveFailureMessage(it)) }
            )
    }

    override suspend fun deleteVariant(variantId: String): Boolean = withContext(dispatchers.io) {
        val existing = dao.findVariantById(variantId) ?: return@withContext true
        runCatching {
            // 显式解除引用，不依赖调用方是否打开外键约束
            dao.detachAssetsFromVariant(existing.id)
            dao.deleteRelationsForVariant(existing.productId, existing.id)
            dao.deleteVariantById(existing.id)
        }.isSuccess
    }

    /* ------------------------------- 素材 ----------------------------- */

    override suspend fun addAsset(
        productId: String,
        draft: ProductAssetDraft
    ): CommerceResult<ProductAsset> = withContext(dispatchers.io) {
        CommerceRules.validate(draft)?.let { return@withContext CommerceResult.Failure(it) }
        if (dao.findProductById(productId) == null) {
            return@withContext CommerceResult.Failure("商品不存在，可能已被删除")
        }

        val variantId = draft.variantId?.takeIf { it.isNotBlank() }
        if (variantId != null) {
            val variant = dao.findVariantById(variantId)
                ?: return@withContext CommerceResult.Failure("SKU 不存在，可能已被删除")
            if (variant.productId != productId) {
                return@withContext CommerceResult.Failure("该 SKU 不属于这件商品")
            }
        }

        val entity = ProductAssetEntity(
            id = idGenerator(),
            productId = productId,
            variantId = variantId,
            assetType = draft.assetType.name,
            assetUrl = CommerceRules.normalizeUrl(draft.assetUrl),
            localPath = CommerceRules.normalizeOptionalText(draft.localPath),
            license = CommerceRules.normalizeOptionalText(draft.license),
            source = CommerceRules.normalizeOptionalText(draft.source),
            createdAt = clock()
        )
        runCatching { dao.insertAsset(entity) }
            .mapCatching { entity.toDomain() }
            .fold(
                onSuccess = { CommerceResult.Success(it) },
                onFailure = { CommerceResult.Failure(saveFailureMessage(it)) }
            )
    }

    override suspend fun deleteAsset(assetId: String): Boolean = withContext(dispatchers.io) {
        val existing = dao.findAssetById(assetId) ?: return@withContext true
        runCatching { dao.deleteAssetById(existing.id) }.isSuccess
    }

    /* --------------------------- 标准参数 ---------------------------- */

    override suspend fun listProductParameters(productId: String): List<ProductParameter> =
        withContext(dispatchers.io) {
            dao.listParameters(productId).map(ProductParameterEntity::toDomain)
        }

    /**
     * 写入一个标准参数。
     *
     * 写库前做三件事（都在这里，UI 不需要重复实现）：
     *  1. 确认商品存在且已选类别（未分类的商品没有标准参数语义，不允许写）；
     *  2. 确认参数属于该类别，防止把任意字符串塞进 parameterId；
     *  3. 按定义标准化一次，把标准单位数值存进 numericValue（否则留空，但**不报错**——
     *     用户写的原文仍然有价值，只是无法参与数值对齐）。
     */
    override suspend fun setProductParameter(
        productId: String,
        parameterId: String,
        rawValue: String
    ): CommerceResult<ProductParameter> = withContext(dispatchers.io) {
        val product = dao.findProductById(productId)
            ?: return@withContext CommerceResult.Failure("商品不存在，可能已被删除")

        val categoryId = CategorySelection.sanitize(product.category)
            ?: return@withContext CommerceResult.Failure("请先为商品选择一个类别，再填写标准参数")
        val category = CategoryRegistry.category(categoryId)
            ?: return@withContext CommerceResult.Failure("商品类别未知，无法保存标准参数")
        val definition = category.attribute(parameterId)
            ?: return@withContext CommerceResult.Failure("「$parameterId」不是「${category.label}」的标准参数")

        val text = rawValue.trim()
        if (text.isEmpty()) {
            return@withContext CommerceResult.Failure("标准参数「${definition.label}」的取值不能为空")
        }
        if (text.length > CommerceDefaults.MAX_TEXT_LENGTH) {
            return@withContext CommerceResult.Failure("标准参数取值过长")
        }

        val normalized = AttributeNormalizer.normalize(definition, text)
        val numeric = normalized.comparable as? ComparableValue.Number
        val now = clock()
        val existing = dao.findParameter(productId, parameterId)

        val entity = ProductParameterEntity(
            id = existing?.id ?: idGenerator(),
            productId = productId,
            parameterId = definition.id,
            rawValue = text,
            numericValue = numeric?.value,
            unit = numeric?.unit?.symbol?.takeIf { it.isNotEmpty() },
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        val action = if (existing == null) {
            "新增"
        } else {
            "更新"
        }
        runCatching {
            if (existing == null) dao.insertParameter(entity) else dao.updateParameter(entity)
        }.mapCatching { entity.toDomain() }
            .fold(
                onSuccess = { CommerceResult.Success(it) },
                onFailure = { CommerceResult.Failure("${action}标准参数失败：${saveFailureMessage(it)}") }
            )
    }

    override suspend fun clearProductParameter(
        productId: String,
        parameterId: String
    ): Boolean = withContext(dispatchers.io) {
        if (dao.findParameter(productId, parameterId) == null) {
            return@withContext false
        }
        runCatching { dao.deleteParameter(productId, parameterId) }.isSuccess
    }

    /* ---------------------------- 商品↔模型 ---------------------------- */

    override suspend fun linkModel(
        productId: String,
        modelId: String,
        variantId: String?,
        isPrimary: Boolean
    ): CommerceResult<ProductModelLink> = withContext(dispatchers.io) {
        if (dao.findProductById(productId) == null) {
            return@withContext CommerceResult.Failure("商品不存在，可能已被删除")
        }

        // 模型必须真实存在：不允许把商品指向一个不存在的模型 ID
        val model: ModelRecord = modelGateway.findModel(modelId)
            ?: return@withContext CommerceResult.Failure("模型不存在，可能已被删除")

        val scope = variantId?.takeIf { it.isNotBlank() } ?: CommerceDefaults.PRODUCT_LEVEL_SCOPE
        if (scope != CommerceDefaults.PRODUCT_LEVEL_SCOPE) {
            val variant = dao.findVariantById(scope)
                ?: return@withContext CommerceResult.Failure("SKU 不存在，可能已被删除")
            if (variant.productId != productId) {
                return@withContext CommerceResult.Failure("该 SKU 不属于这件商品")
            }
        }

        if (dao.findRelation(productId, model.id, scope) != null) {
            return@withContext CommerceResult.Failure("该模型已经关联到这件商品")
        }

        val entity = ProductModelRelationEntity(
            id = idGenerator(),
            productId = productId,
            modelId = model.id,
            variantId = scope,
            isPrimary = isPrimary,
            createdAt = clock()
        )
        runCatching {
            if (isPrimary) {
                dao.clearPrimaryFlags(productId)
            }
            dao.insertRelation(entity)
        }.mapCatching { entity.toDomain() }
            .fold(
                onSuccess = { CommerceResult.Success(it) },
                onFailure = { CommerceResult.Failure(saveFailureMessage(it)) }
            )
    }

    /**
     * 解除关联。
     *
     * 只删 `product_model_relations` 里的一行；模型记录与文件保持原样，
     * 因此同一模型被其它商品引用时不会「一删全废」。
     */
    override suspend fun unlinkModel(
        productId: String,
        modelId: String,
        variantId: String?
    ): Boolean = withContext(dispatchers.io) {
        val scope = variantId?.takeIf { it.isNotBlank() } ?: CommerceDefaults.PRODUCT_LEVEL_SCOPE
        if (dao.findRelation(productId, modelId, scope) == null) {
            return@withContext false
        }
        runCatching { dao.deleteRelation(productId, modelId, scope) }.isSuccess
    }

    /**
     * 批量解除指向某个模型的关联（删除模型专用）。
     *
     * 安全性依赖 [CommerceDao.detachAllForModel] 的单事务语义：要么全部解除完成，
     * 要么（抛异常时）数据库回滚到调用前。上层拿到失败后必须**放弃删除模型**。
     */
    override suspend fun detachModel(modelId: String): CommerceResult<Int> =
        withContext(dispatchers.io) {
            runCatching { dao.detachAllForModel(modelId) }
                .fold(
                    onSuccess = { CommerceResult.Success(it) },
                    onFailure = {
                        CommerceResult.Failure(
                            "解除模型关联失败：${it.message ?: it::class.java.simpleName}"
                        )
                    }
                )
        }

    override suspend fun setPrimaryModel(
        productId: String,
        modelId: String,
        variantId: String?
    ): Boolean = withContext(dispatchers.io) {
        val scope = variantId?.takeIf { it.isNotBlank() } ?: CommerceDefaults.PRODUCT_LEVEL_SCOPE
        val relation = dao.findRelation(productId, modelId, scope)
            ?: return@withContext false
        runCatching {
            dao.clearPrimaryFlags(productId)
            dao.markPrimary(relation.id)
        }.isSuccess
    }

    /* ------------------------------------------------------------------ */

    private fun saveFailureMessage(error: Throwable): String {
        val raw = error.message.orEmpty()
        return when {
            raw.contains("UNIQUE", ignoreCase = true) || raw.contains("constraint", ignoreCase = true) ->
                "保存失败：已存在相同的记录（请检查平台商品 ID / SKU ID）"

            else -> "保存失败：${raw.ifBlank { error::class.java.simpleName }}"
        }
    }
}

/* ---------------------------------------------------------------------- */
/* 实体 <-> 领域模型 映射                                                  */
/* ---------------------------------------------------------------------- */

internal fun ProductEntity.toDomain(): Product = Product(
    id = id,
    platform = CommercePlatform.fromName(platform),
    externalProductId = externalProductId,
    title = title,
    brand = brand,
    description = description,
    priceMinor = priceMinor,
    currency = currency,
    purchaseUrl = purchaseUrl,
    tags = CommerceRules.parseTags(tags),
    createdAt = createdAt,
    updatedAt = updatedAt,
    // 未知类别当作未分类（例如降级安装后读到了新版写入的类别 ID）
    category = CategoryRegistry.category(category)?.id
)

internal fun ProductParameterEntity.toDomain(): ProductParameter = ProductParameter(
    id = id,
    productId = productId,
    parameterId = parameterId,
    rawValue = rawValue,
    numericValue = numericValue,
    unit = unit
)

internal fun ProductVariantEntity.toDomain(): ProductVariant = ProductVariant(
    id = id,
    productId = productId,
    externalSkuId = externalSkuId,
    attributes = ProductAttributes.decode(attributes),
    priceMinor = priceMinor,
    stockStatus = StockStatus.fromName(stockStatus),
    createdAt = createdAt,
    updatedAt = updatedAt
)

internal fun ProductAssetEntity.toDomain(): ProductAsset = ProductAsset(
    id = id,
    productId = productId,
    variantId = variantId,
    assetType = ProductAssetType.fromName(assetType),
    assetUrl = assetUrl,
    localPath = localPath,
    license = license,
    source = source,
    createdAt = createdAt
)

internal fun ModelReferenceRow.toModelReference(): ModelReference {
    val variantScope = variantId.takeIf { it.isNotBlank() }
    val attributes = ProductAttributes.decode(variantAttributes)
    return ModelReference(
        productId = productId,
        productTitle = productTitle,
        brand = brand,
        platformLabel = CommercePlatform.fromName(platform).label,
        variantId = variantScope,
        variantLabel = if (variantScope == null) null else {
            val text = attributes.entries.joinToString(" / ") { "${it.key}:${it.value}" }
            text.ifBlank { variantSku ?: "未命名 SKU" }
        },
        variantSku = variantSku?.takeIf { it.isNotBlank() },
        isPrimary = isPrimary
    )
}

internal fun ProductModelRelationEntity.toDomain(): ProductModelLink = ProductModelLink(
    id = id,
    productId = productId,
    modelId = modelId,
    variantId = variantId.takeIf { it.isNotBlank() },
    isPrimary = isPrimary,
    createdAt = createdAt
)

/* ---------------------------------------------------------------------- */
/* 草稿 -> 实体                                                            */
/* ---------------------------------------------------------------------- */

private fun ProductDraft.toEntity(id: String, createdAt: Long, updatedAt: Long): ProductEntity =
    ProductEntity(
        id = id,
        platform = platform.name,
        externalProductId = CommerceRules.normalizeExternalId(externalProductId),
        title = title.trim(),
        brand = CommerceRules.normalizeOptionalText(brand),
        description = CommerceRules.normalizeOptionalText(description),
        priceMinor = priceMinor,
        currency = CommerceRules.normalizeCurrency(currency) ?: CommerceDefaults.DEFAULT_CURRENCY,
        purchaseUrl = CommerceRules.normalizeUrl(purchaseUrl),
        tags = CommerceRules.encodeTags(tags),
        createdAt = createdAt,
        updatedAt = updatedAt,
        // 未知类别一律落成 null，不让客户端拼出来的假 ID 进库
        category = CategorySelection.sanitize(category)
    )

/** 商品详情从属表的合并快照（kotlinx `combine` 最多 5 个参数，这里嵌套一层）。 */
private data class ProductDetailParts(
    val variants: List<ProductVariant>,
    val assets: List<ProductAsset>,
    val links: List<ProductModelLink>,
    val models: List<ModelRecord>,
    val parameters: List<ProductParameter>
)
