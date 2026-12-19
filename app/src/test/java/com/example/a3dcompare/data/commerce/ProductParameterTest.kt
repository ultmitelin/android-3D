package com.example.a3dcompare.data.commerce

import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.commerce.catalog.CategoryRegistry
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 标准参数持久化测试（Commerce 仓库层）。
 *
 * 覆盖需求里的「数据不被破坏」类要求：
 *  · 参数只存用户写过的值，不会自动回填；
 *  · 写参数必须先有类别，未分类商品不会被塞进标准参数；
 *  · 原始文本永远保留，标准化结果单独存；
 *  · 删除商品时参数随商品一起清掉，模型与 SKU 不受影响。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProductParameterTest {

    private val scheduler = TestCoroutineScheduler()
    private val workDispatcher = UnconfinedTestDispatcher(scheduler)
    private val dispatchers = object : AppDispatchers {
        override val io = workDispatcher
        override val default = workDispatcher
    }

    private lateinit var dao: FakeCommerceDao
    private lateinit var repository: DefaultCommerceRepository

    private val modelRecords = mutableMapOf<String, ModelRecord>()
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
        addModel("model-1")
    }

    /* ---------------------------- 写入 / 读取 --------------------------- */

    @Test
    fun `numeric parameter keeps the raw text and the normalized value`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)

        val result = repository.setProductParameter(product.id, "weight", " 0.21 kg ")

        val parameter = (result as CommerceResult.Success).value
        assertEquals("0.21 kg", parameter.rawValue)
        assertEquals(210.0, parameter.numericValue!!, 1e-9)
        assertEquals("g", parameter.unit)
        assertEquals(
            listOf("weight"),
            repository.listProductParameters(product.id).map { it.parameterId }
        )
    }

    @Test
    fun `updating the same parameter overwrites in place`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)
        repository.setProductParameter(product.id, "weight", "210 g")
        now = 2_000L

        repository.setProductParameter(product.id, "weight", "0.22 kg")

        val parameters = repository.listProductParameters(product.id)
        assertEquals(1, parameters.size)
        assertEquals("0.22 kg", parameters.single().rawValue)
        assertEquals(220.0, parameters.single().numericValue!!, 1e-9)
        assertEquals(1, dao.parameters.size)
    }

    @Test
    fun `text parameter is stored without a numeric value`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)

        val result = repository.setProductParameter(product.id, "midsole_material", "PEBA")

        val parameter = (result as CommerceResult.Success).value
        assertEquals("PEBA", parameter.rawValue)
        assertNull(parameter.numericValue)
        assertNull(parameter.unit)
    }

    @Test
    fun `unstandardizable value is still saved so the original text is not lost`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)

        val result = repository.setProductParameter(product.id, "weight", "0.4 斤")

        val parameter = (result as CommerceResult.Success).value
        assertEquals("0.4 斤", parameter.rawValue)
        assertNull("换算不了就不写数值列，但不报错", parameter.numericValue)
    }

    @Test
    fun `boolean and enum parameters are accepted`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)

        assertTrue(repository.setProductParameter(product.id, "carbon_plate", "有") is CommerceResult.Success)
        assertTrue(repository.setProductParameter(product.id, "shoe_type", "竞速") is CommerceResult.Success)

        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals(
            mapOf("carbon_plate" to "有", "shoe_type" to "竞速"),
            detail.parameterValues
        )
    }

    /* ------------------------------ 校验 ------------------------------ */

    @Test
    fun `parameters require a category first`() = runTest(scheduler) {
        val product = createProduct(category = null)

        val result = repository.setProductParameter(product.id, "weight", "210 g")

        assertTrue(result is CommerceResult.Failure)
        assertTrue((result as CommerceResult.Failure).message.contains("类别"))
        assertTrue(dao.parameters.isEmpty())
    }

    @Test
    fun `unknown parameters and unknown categories are rejected`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)

        val unknownParameter = repository.setProductParameter(product.id, "battery", "5000 mAh")
        assertTrue(unknownParameter is CommerceResult.Failure)
        assertTrue((unknownParameter as CommerceResult.Failure).message.contains("不是"))

        assertTrue(repository.setProductParameter("not-exist", "weight", "210 g") is CommerceResult.Failure)
        assertTrue(dao.parameters.isEmpty())
    }

    @Test
    fun `blank values are rejected instead of silently clearing`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)

        val result = repository.setProductParameter(product.id, "weight", "   ")

        assertTrue(result is CommerceResult.Failure)
        assertTrue(dao.parameters.isEmpty())
    }

    /* ------------------------------ 删除 ------------------------------ */

    @Test
    fun `clear removes only the requested parameter`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)
        repository.setProductParameter(product.id, "weight", "210 g")
        repository.setProductParameter(product.id, "midsole_material", "PEBA")

        assertTrue(repository.clearProductParameter(product.id, "weight"))
        assertFalse(repository.clearProductParameter(product.id, "weight"))

        assertEquals(
            listOf("midsole_material"),
            repository.listProductParameters(product.id).map { it.parameterId }
        )
    }

    @Test
    fun `deleting a product removes its parameters but keeps models`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)
        repository.setProductParameter(product.id, "weight", "210 g")
        repository.linkModel(product.id, "model-1")

        assertTrue(repository.deleteProduct(product.id))

        assertTrue(dao.parameters.isEmpty())
        assertTrue(dao.relations.isEmpty())
        // 模型记录与本地图都不在删除路径上
        assertTrue(modelRecords.containsKey("model-1"))
        assertTrue(dao.models.containsKey("model-1"))
    }

    /* --------------------------- 旧数据兼容 --------------------------- */

    @Test
    fun `legacy product without category keeps working`() = runTest(scheduler) {
        // 模拟 v3 老数据：直接写实体，category 为 null
        dao.products["legacy"] = com.example.a3dcompare.data.db.ProductEntity(
            id = "legacy",
            platform = "TAOBAO",
            externalProductId = "10086",
            title = "老商品",
            brand = null,
            description = null,
            priceMinor = 9_900L,
            currency = "CNY",
            purchaseUrl = null,
            tags = "",
            createdAt = 1L,
            updatedAt = 1L,
            category = null
        )

        val detail = repository.observeProductDetail("legacy").first()!!

        assertNull(detail.product.category)
        assertTrue("老商品没有任何自动生成的标准参数", detail.parameters.isEmpty())
        assertEquals("老商品", detail.product.title)
    }

    @Test
    fun `unknown category written by a newer version is read back as uncategorized`() = runTest(scheduler) {
        dao.products["future"] = com.example.a3dcompare.data.db.ProductEntity(
            id = "future",
            platform = "JD",
            externalProductId = null,
            title = "未来品类商品",
            brand = null,
            description = null,
            priceMinor = null,
            currency = "CNY",
            purchaseUrl = null,
            tags = "",
            createdAt = 1L,
            updatedAt = 1L,
            category = "phone_2027"
        )

        assertNull(repository.observeProductDetail("future").first()!!.product.category)
    }

    @Test
    fun `creating a product with an unknown category stores null`() = runTest(scheduler) {
        val result = repository.createProduct(
            ProductDraft(title = "商品", category = "not_a_category")
        )

        assertNull((result as CommerceResult.Success).value.category)
    }

    @Test
    fun `updating a product keeps its previously saved parameters`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)
        repository.setProductParameter(product.id, "weight", "210 g")

        repository.updateProduct(product.id, ProductDraft(title = "改名后的商品"))

        val detail = repository.observeProductDetail(product.id).first()!!
        assertEquals("改名后的商品", detail.product.title)
        assertEquals("210 g", detail.parameterValues["weight"])
    }

    @Test
    fun `sku attributes are untouched by standard parameters`() = runTest(scheduler) {
        val product = createProduct(category = CategoryRegistry.RUNNING_SHOES)
        val variant = (
            repository.addVariant(
                product.id,
                ProductVariantDraft(
                    externalSkuId = "sku-1",
                    attributes = mapOf("中底材料" to "PEBA", "重量" to "210g")
                )
            ) as CommerceResult.Success
            ).value

        repository.setProductParameter(product.id, "midsole_material", "EVA")

        val detail = repository.observeProductDetail(product.id).first()!!
        val stored = detail.variants.single { it.id == variant.id }
        // 原始属性一字未改：标准参数是另一套数据
        assertEquals(mapOf("中底材料" to "PEBA", "重量" to "210g"), stored.attributes)
        assertEquals("EVA", detail.parameterValues["midsole_material"])
    }

    /* ------------------------------------------------------------------ */

    private suspend fun createProduct(category: String?): Product = (
        repository.createProduct(ProductDraft(title = "跑鞋", category = category))
            as CommerceResult.Success
        ).value

    private fun addModel(id: String) {
        val record = ModelRecord(
            id = id,
            displayName = "模型 $id",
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
        dao.models[id] = ModelEntity(
            id = id,
            displayName = record.displayName,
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
