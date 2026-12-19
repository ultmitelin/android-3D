package com.example.a3dcompare.ui.product

import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.DefaultCommerceRepository
import com.example.a3dcompare.data.commerce.FakeCommerceDao
import com.example.a3dcompare.data.commerce.ProductAssetDraft
import com.example.a3dcompare.data.commerce.ProductAssetType
import com.example.a3dcompare.data.commerce.ProductDraft
import com.example.a3dcompare.data.commerce.ProductVariantDraft
import com.example.a3dcompare.data.db.ModelEntity
import com.example.a3dcompare.data.model.ModelFormat
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
 * [ProductViewModel] 的状态机测试。
 *
 * 用 StandardTestDispatcher 接管 Main（ViewModel 的 viewModelScope），
 * 用 UnconfinedTestDispatcher 承接仓库的 IO 调度，两者共享同一个虚拟时钟，
 * 这样 debounce(180ms) 的搜索不会被真实时间拖慢。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProductViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val mainDispatcher = StandardTestDispatcher(scheduler)
    private val workDispatcher = UnconfinedTestDispatcher(scheduler)

    private lateinit var dao: FakeCommerceDao
    private lateinit var repository: DefaultCommerceRepository
    private lateinit var viewModel: ProductViewModel

    private val modelRecords = mutableMapOf<String, ModelRecord>()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        dao = FakeCommerceDao()
        repository = DefaultCommerceRepository(
            dao = dao,
            modelGateway = { modelId -> modelRecords[modelId] },
            dispatchers = object : AppDispatchers {
                override val io = workDispatcher
                override val default = workDispatcher
            },
            clock = { 1_000L },
            idGenerator = { "id-${dao.products.size + 1}" }
        )
        viewModel = ProductViewModel(repository)
        addModel("model-1", "降噪耳机")
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun initialState_isLoadingUntilFirstEmission() = runTest(scheduler) {
        assertTrue(viewModel.uiState.value.loading)

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.loading)
        assertTrue(state.products.isEmpty())
        assertTrue(state.isEmpty)
        assertNull(state.selected)
    }

    @Test
    fun createProduct_appendsToListAndSelectsIt() = runTest(scheduler) {
        advanceUntilIdle()

        viewModel.createProduct(ProductDraft(title = "主动降噪耳机", priceMinor = 129_900L))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.products.size)
        assertEquals("主动降噪耳机", state.products.first().title)
        assertEquals(state.products.first().id, state.selected?.product?.id)
        assertEquals("已创建「主动降噪耳机」", state.message)
        assertNull(state.busyLabel)
    }

    @Test
    fun createProduct_failureSurfacesReadableMessageAndKeepsSelectionEmpty() = runTest(scheduler) {
        advanceUntilIdle()

        viewModel.createProduct(ProductDraft(title = "  "))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.products.isEmpty())
        assertNull(state.selected)
        assertEquals("商品标题不能为空", state.message)
    }

    @Test
    fun updateProduct_updatesListAndDetail() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "旧标题"))
        advanceUntilIdle()
        val created = viewModel.uiState.value.products.first()

        viewModel.updateProduct(created.id, ProductDraft.from(created).copy(title = "新标题"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("新标题", state.products.first().title)
        assertEquals("新标题", state.selected?.product?.title)
        assertEquals("已更新「新标题」", state.message)
    }

    @Test
    fun deleteProduct_clearsSelectionAndKeepsModelIntact() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "降噪耳机"))
        advanceUntilIdle()
        val created = viewModel.uiState.value.products.first()
        viewModel.linkModel(created.id, "model-1")
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.selected?.models?.size)

        viewModel.deleteProduct(created)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.products.isEmpty())
        assertNull(state.selected)
        assertTrue(state.message!!.startsWith("已删除"))
        // 模型记录没有被商品删除波及
        assertNotNull(modelRecords["model-1"])
        assertEquals(1, dao.models.size)
        assertTrue(dao.relations.isEmpty())
    }

    @Test
    fun linkModel_andUnlinkModel_updateDetailState() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "降噪耳机"))
        advanceUntilIdle()
        val productId = viewModel.uiState.value.products.first().id

        viewModel.linkModel(productId, "model-1", isPrimary = true)
        advanceUntilIdle()

        var detail = viewModel.uiState.value.selected
        assertEquals(1, detail?.models?.size)
        assertTrue(detail!!.models.first().displayName == "降噪耳机")
        assertEquals("模型已关联到商品", viewModel.uiState.value.message)

        viewModel.unlinkModel(productId, "model-1")
        advanceUntilIdle()

        detail = viewModel.uiState.value.selected
        assertTrue(detail!!.models.isEmpty())
        assertEquals("已解除关联，模型本身仍然保留在模型库", viewModel.uiState.value.message)
        assertNotNull(modelRecords["model-1"])
    }

    @Test
    fun linkModel_missingModelShowsFailureMessage() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "降噪耳机"))
        advanceUntilIdle()
        val productId = viewModel.uiState.value.products.first().id

        viewModel.linkModel(productId, "model-unknown")
        advanceUntilIdle()

        assertEquals("模型不存在，可能已被删除", viewModel.uiState.value.message)
        assertTrue(viewModel.uiState.value.selected!!.models.isEmpty())
    }

    @Test
    fun addVariant_updatesDetailAndMessage() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "降噪耳机"))
        advanceUntilIdle()
        val productId = viewModel.uiState.value.products.first().id

        viewModel.addVariant(
            productId,
            ProductVariantDraft(externalSkuId = "sku-1", attributes = mapOf("颜色" to "曜石黑"))
        )
        advanceUntilIdle()

        val detail = viewModel.uiState.value.selected!!
        assertEquals(1, detail.variants.size)
        assertEquals("已添加 SKU：颜色:曜石黑", viewModel.uiState.value.message)
    }

    @Test
    fun search_filtersListWithDebounce() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "主动降噪耳机"))
        viewModel.createProduct(ProductDraft(title = "桌面音箱"))
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.products.size)

        viewModel.setQuery("音箱")
        advanceUntilIdle()

        assertEquals("音箱", viewModel.uiState.value.query)
        assertEquals(1, viewModel.uiState.value.products.size)
        assertEquals("桌面音箱", viewModel.uiState.value.products.first().title)
    }

    @Test
    fun setPlatform_filtersList() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(platform = CommercePlatform.TAOBAO, title = "淘宝耳机"))
        viewModel.createProduct(ProductDraft(platform = CommercePlatform.JD, title = "京东耳机"))
        advanceUntilIdle()

        viewModel.setPlatform(CommercePlatform.JD)
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.products.size)
        assertEquals("京东耳机", viewModel.uiState.value.products.first().title)

        viewModel.setPlatform(null)
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.products.size)
    }

    @Test
    fun dismissMessage_clearsOneShotMessage() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "  "))
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.message)

        viewModel.dismissMessage()

        assertNull(viewModel.uiState.value.message)
    }

    @Test
    fun createProduct_invokesOnSuccessForNavigation() = runTest(scheduler) {
        advanceUntilIdle()

        var createdId: String? = null
        viewModel.createProduct(ProductDraft(title = "降噪耳机")) { createdId = it.id }
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.products.size)
        assertEquals(state.products.first().id, createdId)
    }

    @Test
    fun createProduct_doesNotInvokeOnSuccessOnValidationFailure() = runTest(scheduler) {
        advanceUntilIdle()

        var called = false
        viewModel.createProduct(ProductDraft(title = "  ")) { called = true }
        advanceUntilIdle()

        assertFalse(called)
        assertEquals("商品标题不能为空", viewModel.uiState.value.message)
    }

    @Test
    fun updateProduct_invokesOnSuccessWithUpdatedProduct() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "旧标题"))
        advanceUntilIdle()
        val created = viewModel.uiState.value.products.first()

        var updatedTitle: String? = null
        viewModel.updateProduct(
            created.id,
            ProductDraft.from(created).copy(title = "新标题")
        ) { updatedTitle = it.title }
        advanceUntilIdle()

        assertEquals("新标题", updatedTitle)
    }

    @Test
    fun setPrimaryModel_marksLinkWithoutCreatingNewOne() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "降噪耳机"))
        advanceUntilIdle()
        val productId = viewModel.uiState.value.products.first().id
        viewModel.linkModel(productId, "model-1")
        advanceUntilIdle()

        viewModel.setPrimaryModel(productId, "model-1")
        advanceUntilIdle()

        val detail = viewModel.uiState.value.selected!!
        assertEquals(1, detail.links.size)
        assertTrue(detail.links.first().isPrimary)
        assertEquals("已设为主展示模型", viewModel.uiState.value.message)
    }

    @Test
    fun setPrimaryModel_reportsFailureWhenNotLinked() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "降噪耳机"))
        advanceUntilIdle()
        val productId = viewModel.uiState.value.products.first().id

        viewModel.setPrimaryModel(productId, "model-1")
        advanceUntilIdle()

        assertEquals("设置失败：该模型尚未关联到这件商品", viewModel.uiState.value.message)
    }

    @Test
    fun addAsset_exposesPrimaryImagePathForList() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "降噪耳机"))
        advanceUntilIdle()
        val productId = viewModel.uiState.value.products.first().id

        viewModel.addAsset(
            productId,
            ProductAssetDraft(
                assetType = ProductAssetType.MAIN_IMAGE,
                localPath = "filesDir/product_images/x1.jpg"
            )
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("filesDir/product_images/x1.jpg", state.imageOf(productId))
        assertEquals(1, state.images.size)
    }

    @Test
    fun images_dropEntriesForProductsOutsideCurrentFilter() = runTest(scheduler) {
        advanceUntilIdle()
        viewModel.createProduct(ProductDraft(title = "被过滤掉的商品"))
        advanceUntilIdle()
        val hiddenId = viewModel.uiState.value.products.first().id
        viewModel.createProduct(ProductDraft(title = "保留的商品"))
        advanceUntilIdle()

        viewModel.addAsset(
            hiddenId,
            ProductAssetDraft(
                assetType = ProductAssetType.MAIN_IMAGE,
                localPath = "filesDir/product_images/hidden.jpg"
            )
        )
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.images.size)

        // 搜索把 hiddenId 过滤掉后，图片索引也应同步收敛
        viewModel.setQuery("保留")
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.products.size)
        assertTrue(viewModel.uiState.value.images.isEmpty())
    }

    private fun addModel(id: String, displayName: String) {
        modelRecords[id] = ModelRecord(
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
}
