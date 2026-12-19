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
 * 「删除模型前的引用明细 + 解除关联」的 Commerce 侧测试。
 *
 * 这里验证的是商品侧承诺给模型仓库的能力：
 *  · 能准确说出哪件商品的哪条关联（商品级 / SKU 级、是否主模型）；
 *  · 解除只删关联行，商品 / SKU / 素材 / 其它模型一个都不动；
 *  · 主模型被解除后有确定的接位规则。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelReferenceDetachTest {

    private val scheduler = TestCoroutineScheduler()
    private val workDispatcher = UnconfinedTestDispatcher(scheduler)
    private val dispatchers = object : AppDispatchers {
        override val io = workDispatcher
        override val default = workDispatcher
    }

    private lateinit var dao: FakeCommerceDao
    private lateinit var repository: DefaultCommerceRepository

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
        addModel("model-1", "耳机模型")
        addModel("model-2", "音箱模型")
    }

    /* --------------------------- 引用明细 ---------------------------- */

    @Test
    fun listModelReferences_distinguishesProductLevelAndSkuLevel() = runTest(scheduler) {
        val product = createSampleProduct(
            title = "降噪耳机",
            brand = "某品牌",
            platform = CommercePlatform.TAOBAO
        )
        val variant = addVariant(product.id, sku = "sku-黑-M", attributes = mapOf("颜色" to "黑"))

        repository.linkModel(product.id, "model-1", isPrimary = true)
        repository.linkModel(product.id, "model-1", variantId = variant.id)

        val references = repository.listModelReferences("model-1")

        assertEquals(2, references.size)
        val productLevel = references.first { !it.isVariantLevel }
        assertEquals("降噪耳机", productLevel.productTitle)
        assertEquals("某品牌 · 淘宝", productLevel.sourceLabel)
        assertTrue(productLevel.isPrimary)

        val skuLevel = references.first { it.isVariantLevel }
        assertEquals(variant.id, skuLevel.variantId)
        assertEquals("颜色:黑", skuLevel.variantLabel)
        assertEquals("sku-黑-M", skuLevel.variantSku)
        assertFalse(skuLevel.isPrimary)
    }

    @Test
    fun listModelReferences_returnsOnlyThisModelsLinks() = runTest(scheduler) {
        val product = createSampleProduct()
        repository.linkModel(product.id, "model-1")
        repository.linkModel(product.id, "model-2")

        val references = repository.listModelReferences("model-1")

        assertEquals(1, references.size)
        assertEquals(product.id, references.single().productId)
        assertTrue(repository.listModelReferences("model-not-linked").isEmpty())
    }

    @Test
    fun observeModelUsageCounts_countsDistinctProducts() = runTest(scheduler) {
        val first = createSampleProduct(title = "商品 A")
        val second = createSampleProduct(title = "商品 B")
        repository.linkModel(first.id, "model-1")
        repository.linkModel(second.id, "model-1")
        // 同一商品的第二条关联不应把计数算成 3
        repository.linkModel(first.id, "model-1", variantId = addVariant(first.id, "sku-1").id)
        repository.linkModel(first.id, "model-2")

        val counts = repository.observeModelUsageCounts().first()

        assertEquals(2, counts["model-1"])
        assertEquals(1, counts["model-2"])
    }

    /* --------------------------- 解除关联 ---------------------------- */

    @Test
    fun detachModel_onlyRemovesLinksToThatModel() = runTest(scheduler) {
        val product = createSampleProduct(title = "降噪耳机")
        addLocalImage(product.id)
        repository.linkModel(product.id, "model-1", isPrimary = true)
        repository.linkModel(product.id, "model-2")

        val result = repository.detachModel("model-1")

        assertTrue(result is CommerceResult.Success)
        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(1, detail.links.size)
        assertEquals("model-2", detail.links.single().modelId)
        // 商品、SKU、图片、另一个模型、模型文件全部保留
        assertNotNull(detail.product)
        assertEquals(1, detail.assets.size)
        assertNotNull(detail.models.firstOrNull { it.id == "model-2" })
        assertNotNull(modelRecords["model-1"])
        assertEquals("GLB-CONTENT", modelFiles["model-1.glb"])
    }

    @Test
    fun detachModel_promotesRemainingLinkWhenPrimaryIsDetached() = runTest(scheduler) {
        val product = createSampleProduct()
        repository.linkModel(product.id, "model-1", isPrimary = true)
        now = 5_000L
        repository.linkModel(product.id, "model-2")

        repository.detachModel("model-1")

        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(1, detail.links.size)
        assertEquals("model-2", detail.links.single().modelId)
        assertTrue("主模型应自动接位", detail.links.single().isPrimary)
    }

    @Test
    fun detachModel_leavesNoPrimaryWhenNoLinkRemains() = runTest(scheduler) {
        val product = createSampleProduct()
        repository.linkModel(product.id, "model-1", isPrimary = true)

        repository.detachModel("model-1")

        val detail = repository.observeProductDetail(product.id).first()!!
        assertTrue(detail.links.isEmpty())
        assertTrue("没有任何关联时不应凭空造出主模型", detail.links.none { it.isPrimary })
    }

    @Test
    fun detachModel_doesNotAffectOtherSkuModels() = runTest(scheduler) {
        val product = createSampleProduct()
        val blackVariant = addVariant(product.id, "sku-black")
        val whiteVariant = addVariant(product.id, "sku-white")
        repository.linkModel(product.id, "model-1", variantId = blackVariant.id)
        repository.linkModel(product.id, "model-2", variantId = whiteVariant.id, isPrimary = true)

        repository.detachModel("model-1")

        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(1, detail.links.size)
        val remaining = detail.links.single()
        assertEquals("model-2", remaining.modelId)
        assertEquals(whiteVariant.id, remaining.variantId)
        assertTrue("另一 SKU 的主模型状态不应被改动", remaining.isPrimary)
        // 两个 SKU 本身都还在
        assertEquals(2, detail.variants.size)
    }

    @Test
    fun detachModel_isNoOpWhenModelIsNotLinked() = runTest(scheduler) {
        val product = createSampleProduct()
        repository.linkModel(product.id, "model-2")

        val result = repository.detachModel("model-1")

        assertTrue(result is CommerceResult.Success)
        assertEquals(1, dao.relations.size)
        assertEquals("model-2", dao.relations.values.single().modelId)
    }

    @Test
    fun detachModel_keepsProductRowsAndImages() = runTest(scheduler) {
        val first = createSampleProduct(title = "商品 A")
        val second = createSampleProduct(title = "商品 B")
        addLocalImage(first.id)
        repository.linkModel(first.id, "model-1")
        repository.linkModel(second.id, "model-1")

        repository.detachModel("model-1")

        assertEquals(2, dao.products.size)
        assertEquals(1, dao.assets.size)
        assertEquals(setOf(first.id, second.id), dao.products.keys)
        assertTrue(dao.relations.isEmpty())
    }

    /* ------------------- 模型仓库实际调用的网关 ---------------------- */

    @Test
    fun gateway_delegatesReferenceLookupAndDetach() = runTest(scheduler) {
        val product = createSampleProduct(title = "降噪耳机")
        repository.linkModel(product.id, "model-1", isPrimary = true)
        val gateway = CommerceModelReferenceGateway(repository, dispatchers)

        val references = gateway.referencesOf("model-1")
        assertEquals(1, references.size)
        assertEquals("降噪耳机", references.single().productTitle)

        assertEquals(1, gateway.observeUsageCounts().first()["model-1"])

        assertNull(gateway.detachAll("model-1"))
        assertTrue(repository.listModelReferences("model-1").isEmpty())
    }

    /* ------------------------------------------------------------------ */

    private suspend fun createSampleProduct(
        title: String = "降噪耳机",
        brand: String? = null,
        platform: CommercePlatform = CommercePlatform.MANUAL
    ): Product = (
        repository.createProduct(ProductDraft(title = title, brand = brand, platform = platform))
            as CommerceResult.Success
        ).value

    private suspend fun addVariant(
        productId: String,
        sku: String,
        attributes: Map<String, String> = mapOf("颜色" to "黑")
    ): ProductVariant = (
        repository.addVariant(
            productId,
            ProductVariantDraft(externalSkuId = sku, attributes = attributes)
        ) as CommerceResult.Success
        ).value

    private suspend fun addLocalImage(productId: String) {
        repository.addAsset(
            productId,
            ProductAssetDraft(
                assetType = ProductAssetType.MAIN_IMAGE,
                localPath = "filesDir/product_images/${productId}.jpg"
            )
        )
    }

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
