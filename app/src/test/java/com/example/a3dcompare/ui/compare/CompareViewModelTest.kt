package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.commerce.CommerceRepository
import com.example.a3dcompare.data.commerce.CommerceResult
import com.example.a3dcompare.data.commerce.DefaultCommerceRepository
import com.example.a3dcompare.data.commerce.FakeCommerceDao
import com.example.a3dcompare.data.commerce.ProductDetail
import com.example.a3dcompare.data.commerce.ProductDraft
import com.example.a3dcompare.data.commerce.ProductVariantDraft
import com.example.a3dcompare.data.db.ModelEntity
import com.example.a3dcompare.data.db.ProductModelRelationEntity
import com.example.a3dcompare.data.model.ModelFormat
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelSource
import com.example.a3dcompare.webengine.bridge.CompareSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 商品载入对比页的状态机测试。
 *
 * 覆盖三类约定：
 *  1. 模型选择规则（主模型 / 唯一模型 / 多模型待选 / SKU 级优先 / 无模型降级）；
 *  2. A、B 两个槽位完全独立，任何一侧的操作都不会污染另一侧；
 *  3. 失效引用（商品被删、关联被解除、异步结果迟到）不会留在界面上。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CompareViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val mainDispatcher = StandardTestDispatcher(scheduler)
    private val workDispatcher = UnconfinedTestDispatcher(scheduler)

    private lateinit var dao: FakeCommerceDao
    private lateinit var models: FakeModelRepository
    private lateinit var commerce: DefaultCommerceRepository
    private lateinit var viewModel: CompareViewModel

    private var idCounter = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        dao = FakeCommerceDao()
        models = FakeModelRepository()
        commerce = DefaultCommerceRepository(
            dao = dao,
            modelGateway = { modelId -> models.peek(modelId) },
            dispatchers = object : AppDispatchers {
                override val io = workDispatcher
                override val default = workDispatcher
            },
            clock = { 1_000L },
            idGenerator = { "id-${++idCounter}" }
        )
        viewModel = CompareViewModel(models, commerce)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /* ------------------------------ 基础载入 ------------------------------ */

    @Test
    fun `product with primary model fills slot A with info and model`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "降噪耳机模型")
        val productId = createProduct("降噪耳机", priceMinor = 129_900L, brand = "声海")
        link(productId, "m1", primary = true)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        val context = assertNotNull(state.productA).let { state.productA!! }
        assertEquals("降噪耳机", context.title)
        assertEquals("声海", context.brand)
        assertEquals("¥1,299.00", context.priceText)
        assertEquals("m1", context.modelId)
        assertEquals("m1", state.modelA?.id)
        // B 槽位必须完全不受影响
        assertNull(state.productB)
        assertNull(state.modelB)
        assertTrue(state.slotB is SlotUiState.Empty)
    }

    @Test
    fun `product B loads into slot B without touching slot A`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "模型一")
        addModel("m2", "模型二")
        val first = createProduct("商品一")
        val second = createProduct("商品二")
        link(first, "m1", primary = true)
        link(second, "m2", primary = true)

        viewModel.loadProductIntoSlot(first, CompareSlot.A)
        viewModel.loadProductIntoSlot(second, CompareSlot.B)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("商品一", state.productA?.title)
        assertEquals("m1", state.modelA?.id)
        assertEquals("商品二", state.productB?.title)
        assertEquals("m2", state.modelB?.id)
    }

    @Test
    fun `product without model keeps its info and leaves the viewer empty`() = runTest(scheduler) {
        advanceUntilIdle()
        val productId = createProduct("无线充电板", priceMinor = 19_900L)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("无线充电板", state.productA?.title)
        assertNull(state.productA?.modelId)
        assertNull(state.modelA)
        assertTrue(state.slotA is SlotUiState.Empty)
        assertTrue(state.hasProducts)
    }

    @Test
    fun `clearing slot A leaves slot B untouched`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "模型一")
        addModel("m2", "模型二")
        val first = createProduct("商品一")
        val second = createProduct("商品二")
        link(first, "m1", primary = true)
        link(second, "m2", primary = true)

        viewModel.loadProductIntoSlot(first, CompareSlot.A)
        viewModel.loadProductIntoSlot(second, CompareSlot.B)
        advanceUntilIdle()

        viewModel.clearProductFromSlot(CompareSlot.A)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.productA)
        assertNull(state.modelA)
        assertEquals("商品二", state.productB?.title)
        assertEquals("m2", state.modelB?.id)
    }

    /* --------------------------- 模型选择规则 --------------------------- */

    @Test
    fun `single link without primary is used automatically`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "唯一模型")
        val productId = createProduct("只有一个模型的商品")
        link(productId, "m1", primary = false)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()

        assertEquals("m1", viewModel.uiState.value.modelA?.id)
        assertEquals("m1", viewModel.uiState.value.productA?.modelId)
    }

    @Test
    fun `multiple links without primary ask the user instead of guessing`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "黑色模型")
        addModel("m2", "白色模型")
        val productId = createProduct("多模型商品")
        link(productId, "m1")
        link(productId, "m2")

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        val context = assertNotNull(state.productA).let { state.productA!! }
        assertTrue(context.requiresModelChoice)
        assertEquals(2, context.modelCandidates.size)
        // 不随意挑一个：槽位保持空模型
        assertNull(state.modelA)

        viewModel.chooseProductModel("m2", CompareSlot.A)
        advanceUntilIdle()

        assertEquals("m2", viewModel.uiState.value.modelA?.id)
        assertFalse(viewModel.uiState.value.productA!!.requiresModelChoice)
    }

    @Test
    fun `variant level model wins over the product level one`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m-product", "商品级模型")
        addModel("m-black", "黑色款模型")
        val productId = createProduct("耳机")
        val blackVariant = addVariant(productId, mapOf("颜色" to "黑"))
        link(productId, "m-product", primary = true)
        link(productId, "m-black", variantId = blackVariant)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()
        assertEquals("m-product", viewModel.uiState.value.modelA?.id)

        viewModel.selectProductVariant(productId, blackVariant, CompareSlot.A)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("m-black", state.modelA?.id)
        assertEquals(blackVariant, state.productA?.selectedVariantId)
    }

    @Test
    fun `sku without its own model falls back to the product level primary`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m-product", "商品级模型")
        addModel("m-black", "黑色款模型")
        val productId = createProduct("耳机")
        val blackVariant = addVariant(productId, mapOf("颜色" to "黑"))
        val whiteVariant = addVariant(productId, mapOf("颜色" to "白"))
        link(productId, "m-product", primary = true)
        link(productId, "m-black", variantId = blackVariant)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()
        viewModel.selectProductVariant(productId, blackVariant, CompareSlot.A)
        advanceUntilIdle()
        assertEquals("m-black", viewModel.uiState.value.modelA?.id)

        // 白色款没有专属模型 → 回退到商品级主模型
        viewModel.selectProductVariant(productId, whiteVariant, CompareSlot.A)
        advanceUntilIdle()

        assertEquals("m-product", viewModel.uiState.value.modelA?.id)
        assertEquals(whiteVariant, viewModel.uiState.value.productA?.selectedVariantId)
    }

    @Test
    fun `stale sku call from another product is ignored`() = runTest(scheduler) {
        advanceUntilIdle()
        val first = createProduct("商品一")
        val second = createProduct("商品二")
        val variant = addVariant(second, mapOf("尺寸" to "M"))

        viewModel.loadProductIntoSlot(first, CompareSlot.A)
        advanceUntilIdle()

        // 旧界面的回调（productId 属于另一件商品）不能写进当前槽位
        viewModel.selectProductVariant(second, variant, CompareSlot.A)
        advanceUntilIdle()

        assertEquals(first, viewModel.uiState.value.productA?.productId)
        assertNull(viewModel.uiState.value.productA?.selectedVariantId)
    }

    @Test
    fun `link pointing to a deleted model surfaces a readable error`() = runTest(scheduler) {
        advanceUntilIdle()
        val productId = createProduct("失联商品")
        // 绕过仓库直接写关联：模拟「关联还在、模型已没有」的历史脏数据
        dao.insertRelation(
            ProductModelRelationEntity(
                id = "rel-ghost",
                productId = productId,
                modelId = "ghost-model",
                variantId = "",
                isPrimary = false,
                createdAt = 1L
            )
        )

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(ProductModelResolver.MISSING_MODEL_MESSAGE, state.productA?.modelError)
        assertNull(state.modelA)
        assertEquals("失联商品", state.productA?.title)
    }

    /* ---------------------------- 失效引用 ----------------------------- */

    @Test
    fun `deleting the product cleans the slot and tells the user`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "模型一")
        val productId = createProduct("会被删除的商品")
        link(productId, "m1", primary = true)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.modelA)

        commerce.deleteProduct(productId)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(true, state.productA?.missing)
        assertNull(state.modelA)
        assertNotNull(state.productNotice)
    }

    @Test
    fun `unlinking the model clears the viewer but keeps product info`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "模型一")
        val productId = createProduct("解绑商品")
        link(productId, "m1", primary = true)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()
        assertEquals("m1", viewModel.uiState.value.modelA?.id)

        commerce.unlinkModel(productId, "m1")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.modelA)
        assertEquals("解绑商品", state.productA?.title)
    }

    @Test
    fun `deleting the selected sku falls back to the product level model`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m-product", "商品级模型")
        addModel("m-black", "黑色款模型")
        val productId = createProduct("耳机")
        val blackVariant = addVariant(productId, mapOf("颜色" to "黑"))
        link(productId, "m-product", primary = true)
        link(productId, "m-black", variantId = blackVariant)

        viewModel.loadProductIntoSlot(productId, CompareSlot.A)
        advanceUntilIdle()
        viewModel.selectProductVariant(productId, blackVariant, CompareSlot.A)
        advanceUntilIdle()
        assertEquals("m-black", viewModel.uiState.value.modelA?.id)

        commerce.deleteVariant(blackVariant)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("m-product", state.modelA?.id)
        assertNull(state.productA?.selectedVariantId)
        assertEquals(0, state.productA?.variants?.size)
    }

    @Test
    fun `a slow load for the previous product cannot overwrite the newer one`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m-old", "旧模型")
        addModel("m-new", "新模型")
        val oldProduct = createProduct("旧商品")
        val newProduct = createProduct("新商品")
        link(oldProduct, "m-old", primary = true)
        link(newProduct, "m-new", primary = true)

        // 旧商品的详情故意慢 500ms、新商品 10ms：先发起的请求后到达
        val delayed = object : CommerceRepository by commerce {
            override fun observeProductDetail(productId: String): Flow<ProductDetail?> = flow {
                delay(if (productId == oldProduct) 500L else 10L)
                emitAll(commerce.observeProductDetail(productId))
            }
        }
        val delayedViewModel = CompareViewModel(models, delayed)

        delayedViewModel.loadProductIntoSlot(oldProduct, CompareSlot.A)
        delayedViewModel.loadProductIntoSlot(newProduct, CompareSlot.A)
        advanceUntilIdle()

        assertEquals("新商品", delayedViewModel.uiState.value.productA?.title)
        assertEquals("m-new", delayedViewModel.uiState.value.modelA?.id)
    }

    /* -------------------------- 原有纯模型对比 -------------------------- */

    @Test
    fun `manual model comparison still works without any product`() = runTest(scheduler) {
        advanceUntilIdle()
        addModel("m1", "纯模型")
        val record = models.peek("m1")!!

        viewModel.selectModel(CompareSlot.A, record)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("m1", state.modelA?.id)
        assertTrue(state.slotA is SlotUiState.Loading)
        assertNull(state.productA)
        assertFalse(state.hasProducts)
    }

    /* ------------------------------ 辅助 -------------------------------- */

    private suspend fun createProduct(
        title: String,
        priceMinor: Long? = null,
        brand: String? = null
    ): String {
        val result = commerce.createProduct(
            ProductDraft(title = title, priceMinor = priceMinor, brand = brand)
        )
        return (result as CommerceResult.Success).value.id
    }

    private suspend fun addVariant(productId: String, attributes: Map<String, String>): String {
        val result = commerce.addVariant(productId, ProductVariantDraft(attributes = attributes))
        return (result as CommerceResult.Success).value.id
    }

    private suspend fun link(
        productId: String,
        modelId: String,
        variantId: String? = null,
        primary: Boolean = false
    ) {
        commerce.linkModel(productId, modelId, variantId = variantId, isPrimary = primary)
    }

    private fun addModel(id: String, displayName: String) {
        models.put(record(id, displayName))
        // 详情里的 models 来自 SQL 联查，必须同时写进 fake DAO 的 models 表
        dao.models[id] = ModelEntity(
            id = id,
            displayName = displayName,
            storedFileName = "$id.glb",
            format = "glb",
            sizeBytes = 1024L,
            source = ModelSource.BUNDLED.name,
            category = "内置",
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

    private fun record(id: String, displayName: String): ModelRecord = ModelRecord(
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
}
