package com.example.a3dcompare.data.commerce

import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.db.ModelEntity
import com.example.a3dcompare.data.model.ModelFormat
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Commerce 仓库的业务规则测试（纯 JVM，无 Room / 无 Robolectric）。
 *
 * 重点覆盖需求里最容易出错的两条不变量：
 *  1. 删除商品 → 商品侧数据清空，但模型记录与模型文件一个字节都不变；
 *  2. 一个模型可以被多个商品引用，解除其中一个不影响其它。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultCommerceRepositoryTest {

    private val scheduler = TestCoroutineScheduler()
    private val workDispatcher = UnconfinedTestDispatcher(scheduler)
    private val dispatchers = object : AppDispatchers {
        override val io = workDispatcher
        override val default = workDispatcher
    }

    private lateinit var dao: FakeCommerceDao
    private lateinit var repository: DefaultCommerceRepository

    /** 模拟模型库：元数据 + 文件内容（filesDir/models/ 的替身）。 */
    private val modelRecords = mutableMapOf<String, ModelRecord>()
    private val modelFiles = mutableMapOf<String, String>()

    private var now = 1_000L
    private var idCounter = 0

    @Before
    fun setUp() {
        dao = FakeCommerceDao()
        repository = DefaultCommerceRepository(
            dao = dao,
            modelGateway = { modelId -> modelRecords[modelId] },
            dispatchers = dispatchers,
            clock = { now },
            idGenerator = { "id-${++idCounter}" }
        )
        addModel("model-1", "降噪耳机")
        addModel("model-2", "桌面音箱")
    }

    /* ------------------------------ 创建 ------------------------------ */

    @Test
    fun createProduct_normalizesFieldsAndPersists() = runTest(scheduler) {
        val result = repository.createProduct(
            ProductDraft(
                platform = CommercePlatform.JD,
                externalProductId = " 10086 ",
                title = "  主动降噪耳机  ",
                brand = "  某品牌 ",
                description = "  40dB 降噪 ",
                priceMinor = 129_900L,
                purchaseUrl = " https://item.jd.com/10086.html ",
                tags = listOf("耳机", "耳机", " 降噪 ")
            )
        )

        val product = (result as CommerceResult.Success).value
        assertEquals("主动降噪耳机", product.title)
        assertEquals("10086", product.externalProductId)
        assertEquals("某品牌", product.brand)
        assertEquals("https://item.jd.com/10086.html", product.purchaseUrl)
        assertEquals(listOf("耳机", "降噪"), product.tags)
        assertEquals(CommerceRules.DEFAULT_CURRENCY, product.currency)
        assertEquals(1_000L, product.createdAt)
        assertEquals(1_000L, product.updatedAt)

        assertEquals(1, dao.products.size)
        assertEquals(product.id, repository.getProduct(product.id)?.id)
    }

    @Test
    fun createProduct_rejectsBlankTitleAndWritesNothing() = runTest(scheduler) {
        val result = repository.createProduct(ProductDraft(title = "   "))

        assertTrue(result is CommerceResult.Failure)
        assertEquals("商品标题不能为空", (result as CommerceResult.Failure).message)
        assertTrue(dao.products.isEmpty())
    }

    @Test
    fun createProduct_rejectsInvalidPrice() = runTest(scheduler) {
        val negative = repository.createProduct(ProductDraft(title = "耳机", priceMinor = -1))
        val tooExpensive = repository.createProduct(
            ProductDraft(title = "耳机", priceMinor = CommerceDefaults.MAX_PRICE_MINOR + 1)
        )

        assertTrue(negative is CommerceResult.Failure)
        assertTrue(tooExpensive is CommerceResult.Failure)
        assertTrue(dao.products.isEmpty())
    }

    @Test
    fun createProduct_rejectsNonHttpPurchaseUrl() = runTest(scheduler) {
        val result = repository.createProduct(
            ProductDraft(title = "耳机", purchaseUrl = "javascript:alert(1)")
        )

        assertTrue(result is CommerceResult.Failure)
        assertEquals(
            "购买链接需以 http:// 或 https:// 开头",
            (result as CommerceResult.Failure).message
        )
        assertTrue(dao.products.isEmpty())
    }

    @Test
    fun createProduct_rejectsDuplicateExternalIdWithinSamePlatformOnly() = runTest(scheduler) {
        val first = repository.createProduct(
            ProductDraft(
                platform = CommercePlatform.TAOBAO,
                externalProductId = "abc",
                title = "耳机"
            )
        )
        val duplicated = repository.createProduct(
            ProductDraft(
                platform = CommercePlatform.TAOBAO,
                externalProductId = "abc",
                title = "另一个耳机"
            )
        )
        val otherPlatform = repository.createProduct(
            ProductDraft(
                platform = CommercePlatform.JD,
                externalProductId = "abc",
                title = "京东耳机"
            )
        )

        assertTrue(first is CommerceResult.Success)
        assertTrue(duplicated is CommerceResult.Failure)
        assertEquals(
            "该平台下已存在相同外部商品 ID 的商品",
            (duplicated as CommerceResult.Failure).message
        )
        assertTrue(otherPlatform is CommerceResult.Success)
        assertEquals(2, dao.products.size)
    }

    /* ------------------------------ 修改 ------------------------------ */

    @Test
    fun updateProduct_keepsCreatedAtAndAppliesNewValues() = runTest(scheduler) {
        val created = createSampleProduct()
        now = 5_000L

        val result = repository.updateProduct(
            created.id,
            ProductDraft.from(created).copy(title = "改款耳机", priceMinor = 99_900L)
        )

        val updated = (result as CommerceResult.Success).value
        assertEquals("改款耳机", updated.title)
        assertEquals(99_900L, updated.priceMinor)
        assertEquals(created.createdAt, updated.createdAt)
        assertEquals(5_000L, updated.updatedAt)
    }

    @Test
    fun updateProduct_failsWhenProductMissing() = runTest(scheduler) {
        val result = repository.updateProduct("not-exist", ProductDraft(title = "耳机"))

        assertTrue(result is CommerceResult.Failure)
        assertEquals("商品不存在，可能已被删除", (result as CommerceResult.Failure).message)
    }

    /* -------------------------- 删除（关键不变量） -------------------------- */

    @Test
    fun deleteProduct_removesCommerceRowsButKeepsModelAndFile() = runTest(scheduler) {
        val product = createSampleProduct()
        repository.addVariant(product.id, ProductVariantDraft(externalSkuId = "sku-1"))
        repository.addAsset(
            product.id,
            ProductAssetDraft(assetType = ProductAssetType.MAIN_IMAGE, assetUrl = "https://img.example.com/a.jpg")
        )
        repoLink(product.id, "model-1")

        assertTrue(repository.isModelReferenced("model-1"))
        // 两条内置模型的二进制都在
        assertEquals(2, modelFiles.size)

        val deleted = repository.deleteProduct(product.id)

        assertTrue(deleted)
        assertTrue("商品应被删除", dao.products.isEmpty())
        assertTrue("SKU 应级联删除", dao.variants.isEmpty())
        assertTrue("素材应级联删除", dao.assets.isEmpty())
        assertTrue("关联行应级联删除", dao.relations.isEmpty())

        // 模型侧完全不受影响：记录还在、文件还在、也能被别的商品继续引用
        assertNotNull(modelRecords["model-1"])
        assertEquals("GLB-CONTENT", modelFiles["model-1.glb"])
        assertFalse(repository.isModelReferenced("model-1"))
        // 模型库里两条内置模型一条不少
        assertEquals(2, dao.models.size)
    }

    @Test
    fun deleteProduct_isIdempotent() = runTest(scheduler) {
        assertTrue(repository.deleteProduct("not-exist"))
    }

    @Test
    fun deleteProduct_keepsModelEvenWhenOtherProductUsesIt() = runTest(scheduler) {
        val first = createSampleProduct(title = "商品 A")
        val second = createSampleProduct(title = "商品 B")
        repoLink(first.id, "model-1")
        repoLink(second.id, "model-1")

        val productsForModel = repository.observeProductsForModel("model-1").first()
        assertEquals(2, productsForModel.size)

        repository.deleteProduct(first.id)

        assertEquals(1, repository.observeProductsForModel("model-1").first().size)
        assertNotNull(modelRecords["model-1"])
        assertEquals("GLB-CONTENT", modelFiles["model-1.glb"])
        assertTrue(repository.isModelReferenced("model-1"))
    }

    /* ----------------------------- 列表 / 搜索 ---------------------------- */

    @Test
    fun search_matchesTitleBrandTagsAndDescription() = runTest(scheduler) {
        repository.createProduct(
            ProductDraft(title = "主动降噪耳机", brand = "声学实验室", tags = listOf("无线"))
        )
        repository.createProduct(
            ProductDraft(title = "桌面音箱", description = "适合书房的 2.0 声道")
        )

        assertEquals(1, repository.observeProducts(query = "降噪").first().size)
        assertEquals(1, repository.observeProducts(query = "声学").first().size)
        assertEquals(1, repository.observeProducts(query = "无线").first().size)
        assertEquals(1, repository.observeProducts(query = "书房").first().size)
        assertEquals(2, repository.observeProducts(query = "").first().size)
        assertEquals(0, repository.observeProducts(query = "冰箱").first().size)
    }

    @Test
    fun search_filtersByPlatform() = runTest(scheduler) {
        repository.createProduct(ProductDraft(platform = CommercePlatform.TAOBAO, title = "淘宝耳机"))
        repository.createProduct(ProductDraft(platform = CommercePlatform.JD, title = "京东耳机"))

        assertEquals(1, repository.observeProducts(platform = CommercePlatform.TAOBAO).first().size)
        assertEquals(2, repository.observeProducts(platform = null).first().size)
    }

    /* --------------------------- 商品 ↔ 模型 --------------------------- */

    @Test
    fun linkModel_showsUpInProductDetailWithModelMetadata() = runTest(scheduler) {
        val product = createSampleProduct()

        val result = repoLink(product.id, "model-1")

        assertTrue(result is CommerceResult.Success)
        val detail = repository.observeProductDetail(product.id).first()
        assertNotNull(detail)
        assertEquals(1, detail!!.models.size)
        assertEquals("降噪耳机", detail.models.first().displayName)
        assertEquals(setOf("model-1"), detail.linkedModelIds)
    }

    @Test
    fun linkModel_allowsSameModelOnMultipleProducts() = runTest(scheduler) {
        val first = createSampleProduct(title = "商品 A")
        val second = createSampleProduct(title = "商品 B")

        assertTrue(repoLink(first.id, "model-1") is CommerceResult.Success)
        assertTrue(repoLink(second.id, "model-1") is CommerceResult.Success)

        assertEquals(2, repository.observeProductsForModel("model-1").first().size)
        // 同一模型上两条关联（两个商品各一条）
        assertEquals(2, dao.relations.count { it.value.modelId == "model-1" })
    }

    @Test
    fun linkModel_rejectsDuplicateRelation() = runTest(scheduler) {
        val product = createSampleProduct()
        repoLink(product.id, "model-1")

        val duplicated = repoLink(product.id, "model-1")

        assertTrue(duplicated is CommerceResult.Failure)
        assertEquals("该模型已经关联到这件商品", (duplicated as CommerceResult.Failure).message)
        assertEquals(1, dao.relations.size)
    }

    @Test
    fun linkModel_rejectsUnknownModel() = runTest(scheduler) {
        val product = createSampleProduct()

        val result = repoLink(product.id, "model-unknown")

        assertTrue(result is CommerceResult.Failure)
        assertEquals("模型不存在，可能已被删除", (result as CommerceResult.Failure).message)
        assertTrue(dao.relations.isEmpty())
    }

    @Test
    fun linkModel_rejectsVariantFromAnotherProduct() = runTest(scheduler) {
        val owner = createSampleProduct(title = "商品 A")
        val other = createSampleProduct(title = "商品 B")
        val variant = (
            repository.addVariant(owner.id, ProductVariantDraft(externalSkuId = "sku-a"))
                as CommerceResult.Success
            ).value

        val result = repository.linkModel(other.id, "model-1", variantId = variant.id)

        assertTrue(result is CommerceResult.Failure)
        assertEquals("该 SKU 不属于这件商品", (result as CommerceResult.Failure).message)
    }

    @Test
    fun linkModel_asPrimaryDemotesOtherLinks() = runTest(scheduler) {
        val product = createSampleProduct()
        repoLink(product.id, "model-1")
        val primary = repoLink(product.id, "model-2", isPrimary = true)

        assertTrue(primary is CommerceResult.Success)
        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(1, detail.links.count { it.isPrimary })
        assertEquals("model-2", detail.links.first { it.isPrimary }.modelId)
    }

    @Test
    fun unlinkModel_removesOnlyTheLink() = runTest(scheduler) {
        val product = createSampleProduct()
        repoLink(product.id, "model-1")

        assertTrue(repository.unlinkModel(product.id, "model-1"))
        assertFalse(repository.unlinkModel(product.id, "model-1"))

        assertTrue(dao.relations.isEmpty())
        assertNotNull(modelRecords["model-1"])
        assertEquals("GLB-CONTENT", modelFiles["model-1.glb"])
    }

    @Test
    fun unlinkModel_withVariantScopeOnlyRemovesThatScope() = runTest(scheduler) {
        val product = createSampleProduct()
        val variant = (
            repository.addVariant(product.id, ProductVariantDraft(externalSkuId = "sku-1"))
                as CommerceResult.Success
            ).value
        repoLink(product.id, "model-1")
        repository.linkModel(product.id, "model-1", variantId = variant.id)

        assertTrue(repository.unlinkModel(product.id, "model-1", variantId = variant.id))
        assertEquals(1, dao.relations.size)
        assertNull(dao.relations.values.first().variantId.takeIf { it.isNotBlank() })
    }

    /* ------------------------------- SKU ------------------------------ */

    @Test
    fun setPrimaryModel_promotesExistingLinkAndDemotesOthers() = runTest(scheduler) {
        val product = createSampleProduct()
        repoLink(product.id, "model-1")
        repoLink(product.id, "model-2")

        assertTrue(repository.setPrimaryModel(product.id, "model-2"))

        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(1, detail.links.count { it.isPrimary })
        assertEquals("model-2", detail.links.first { it.isPrimary }.modelId)

        assertTrue(repository.setPrimaryModel(product.id, "model-1"))
        val updated = repository.observeProductDetail(product.id).first()!!
        assertEquals("model-1", updated.links.first { it.isPrimary }.modelId)
        // 换主模型不新建关联
        assertEquals(2, updated.links.size)
    }

    @Test
    fun setPrimaryModel_returnsFalseWhenNotLinked() = runTest(scheduler) {
        val product = createSampleProduct()

        assertFalse(repository.setPrimaryModel(product.id, "model-1"))
        assertTrue(dao.relations.isEmpty())
    }

    @Test
    fun setPrimaryModel_findsSkuScopedLink() = runTest(scheduler) {
        val product = createSampleProduct()
        val variant = (
            repository.addVariant(product.id, ProductVariantDraft(externalSkuId = "sku-1"))
                as CommerceResult.Success
            ).value
        repository.linkModel(product.id, "model-1", variantId = variant.id)

        assertTrue(repository.setPrimaryModel(product.id, "model-1", variantId = variant.id))
        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(variant.id, detail.links.first { it.isPrimary }.variantId)
    }

    /* ------------------------------ 主图索引 ------------------------------ */

    @Test
    fun observePrimaryImagePaths_onlyIncludesLocalMainImages() = runTest(scheduler) {
        val first = createSampleProduct(title = "商品 A")
        val second = createSampleProduct(title = "商品 B")

        // A：两张主图（应取最早那张）+ 一张仅远端地址的素材（应被忽略）
        repository.addAsset(
            first.id,
            ProductAssetDraft(
                assetType = ProductAssetType.MAIN_IMAGE,
                localPath = "filesDir/product_images/a1.jpg"
            )
        )
        repository.addAsset(
            first.id,
            ProductAssetDraft(
                assetType = ProductAssetType.MAIN_IMAGE,
                localPath = "filesDir/product_images/a2.jpg"
            )
        )
        repository.addAsset(
            first.id,
            ProductAssetDraft(
                assetType = ProductAssetType.GALLERY_IMAGE,
                localPath = "filesDir/product_images/g1.jpg"
            )
        )
        repository.addAsset(
            second.id,
            ProductAssetDraft(
                assetType = ProductAssetType.MAIN_IMAGE,
                assetUrl = "https://img.example.com/b.jpg"
            )
        )

        val images = repository.observePrimaryImagePaths().first()

        assertEquals(1, images.size)
        assertEquals("filesDir/product_images/a1.jpg", images[first.id])
        assertFalse(second.id in images)
    }

    /* ------------------------------- SKU ------------------------------ */

    @Test
    fun variant_addUpdateDeleteRoundTrip() = runTest(scheduler) {
        val product = createSampleProduct()

        val added = repository.addVariant(
            product.id,
            ProductVariantDraft(
                externalSkuId = "sku-1",
                attributes = mapOf("颜色" to "曜石黑", "尺寸" to "M"),
                priceMinor = 99_900L,
                stockStatus = StockStatus.IN_STOCK
            )
        )
        val variant = (added as CommerceResult.Success).value
        assertEquals(mapOf("颜色" to "曜石黑", "尺寸" to "M"), variant.attributes)

        now = 9_000L
        val updated = repository.updateVariant(
            variant.id,
            ProductVariantDraft(
                externalSkuId = "sku-1",
                attributes = mapOf("颜色" to "云雾白"),
                stockStatus = StockStatus.OUT_OF_STOCK
            )
        )
        assertTrue(updated is CommerceResult.Success)
        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(1, detail.variants.size)
        assertEquals(StockStatus.OUT_OF_STOCK, detail.variants.first().stockStatus)
        assertEquals(mapOf("颜色" to "云雾白"), detail.variants.first().attributes)

        assertTrue(repository.deleteVariant(variant.id))
        assertTrue(dao.variants.isEmpty())
    }

    @Test
    fun variant_rejectsDuplicateSku() = runTest(scheduler) {
        val product = createSampleProduct()
        repository.addVariant(product.id, ProductVariantDraft(externalSkuId = "sku-1"))

        val duplicated = repository.addVariant(product.id, ProductVariantDraft(externalSkuId = "sku-1"))

        assertTrue(duplicated is CommerceResult.Failure)
        assertEquals("该商品下已存在相同 SKU ID", (duplicated as CommerceResult.Failure).message)
    }

    @Test
    fun deleteVariant_detachesAssetsAndVariantScopedLinks() = runTest(scheduler) {
        val product = createSampleProduct()
        val variant = (
            repository.addVariant(product.id, ProductVariantDraft(externalSkuId = "sku-1"))
                as CommerceResult.Success
            ).value
        repository.addAsset(
            product.id,
            ProductAssetDraft(
                variantId = variant.id,
                assetType = ProductAssetType.GALLERY_IMAGE,
                assetUrl = "https://img.example.com/g.jpg"
            )
        )
        repository.linkModel(product.id, "model-1", variantId = variant.id)

        assertTrue(repository.deleteVariant(variant.id))

        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(1, detail.assets.size)
        assertNull(detail.assets.first().variantId)
        assertTrue("SKU 级关联应随 SKU 一起清理", detail.links.isEmpty())
        assertNotNull(modelRecords["model-1"])
    }

    /* ------------------------------- 素材 ----------------------------- */

    @Test
    fun asset_requiresRemoteUrlOrLocalPath() = runTest(scheduler) {
        val product = createSampleProduct()

        val result = repository.addAsset(product.id, ProductAssetDraft())

        assertTrue(result is CommerceResult.Failure)
        assertEquals("素材需要提供远端地址或本地路径", (result as CommerceResult.Failure).message)
    }

    @Test
    fun asset_localPathIsKeptAndPrefersLocalLocation() = runTest(scheduler) {
        val product = createSampleProduct()

        val result = repository.addAsset(
            product.id,
            ProductAssetDraft(
                assetType = ProductAssetType.MODEL_3D,
                assetUrl = "https://cdn.example.com/model.glb",
                localPath = "filesDir/models/model-1.glb",
                license = "平台授权",
                source = "taobao-import"
            )
        )

        val asset = (result as CommerceResult.Success).value
        assertTrue(asset.isLocal)
        assertEquals("filesDir/models/model-1.glb", asset.location)
        assertEquals("平台授权", asset.license)
    }

    /* ------------------------------------------------------------------ */

    private suspend fun createSampleProduct(title: String = "降噪耳机"): Product =
        (repository.createProduct(ProductDraft(title = title)) as CommerceResult.Success).value

    private suspend fun repoLink(
        productId: String,
        modelId: String,
        isPrimary: Boolean = false
    ): CommerceResult<ProductModelLink> = repository.linkModel(productId, modelId, isPrimary = isPrimary)

    private fun addModel(id: String, displayName: String) {
        val record = ModelRecord(
            id = id,
            displayName = displayName,
            storedFileName = "$id.glb",
            format = ModelFormat.GLB,
            sizeBytes = 1024L,
            source = ModelSource.BUNDLED,
            category = "内置",
            tags = emptyList(),
            createdAt = 0L,
            updatedAt = 0L,
            lastOpenedAt = null,
            originUrl = null,
            note = null,
            favorite = false,
            importWarning = null
        )
        modelRecords[id] = record
        modelFiles[record.storedFileName] = "GLB-CONTENT"
        dao.models[id] = ModelEntity(
            id = id,
            displayName = displayName,
            storedFileName = record.storedFileName,
            format = "glb",
            sizeBytes = record.sizeBytes,
            source = ModelSource.BUNDLED.name,
            category = record.category,
            tags = "",
            createdAt = 0L,
            updatedAt = 0L,
            lastOpenedAt = null,
            originUrl = null,
            note = null,
            favorite = false,
            importWarning = null,
            orientation = null
        )
    }
}
