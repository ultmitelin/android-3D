package com.example.a3dcompare.ui.library

import android.net.Uri
import com.example.a3dcompare.data.files.DemoModelFactory
import com.example.a3dcompare.data.model.LibraryStats
import com.example.a3dcompare.data.model.ModelBulkDeleteResult
import com.example.a3dcompare.data.model.ModelDeleteResult
import com.example.a3dcompare.data.model.ModelFormat
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelReference
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.model.ModelSaveResult
import com.example.a3dcompare.data.model.ModelSource
import com.example.a3dcompare.data.model.ModelUsage
import com.example.a3dcompare.data.model.OrphanReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * [LibraryViewModel] 的删除流程状态机测试。
 *
 * 关注点不是「引用判断本身」（那由仓库层测试覆盖），而是：
 *  · 有引用 / 无引用是否弹对弹窗；
 *  · 「解除关联后删除」是否强制二次确认；
 *  · 在取消、解绑失败、仍有残留引用、检查失败这几种情况下，模型是否**确实没被删**。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val mainDispatcher = StandardTestDispatcher(scheduler)

    private lateinit var repository: FakeLibraryModelRepository
    private lateinit var viewModel: LibraryViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        repository = FakeLibraryModelRepository(
            listOf(record("model-1"), record("model-2"))
        )
        viewModel = LibraryViewModel(repository)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun requestDelete_withoutReferences_opensPlainConfirmDialog() = runTest(scheduler) {
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()

        val dialog = viewModel.uiState.value.deleteDialog!!
        assertFalse(dialog.checking)
        assertFalse(dialog.isReferenced)
        assertEquals("model-1", dialog.model.id)
    }

    @Test
    fun requestDelete_withReferences_showsProductCountAndSkuInfo() = runTest(scheduler) {
        repository.setReferences(
            "model-1",
            listOf(
                reference(productId = "p1", title = "商品 A", isPrimary = true),
                reference(productId = "p1", title = "商品 A", variantId = "v1"),
                reference(productId = "p2", title = "商品 B")
            )
        )

        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()

        val dialog = viewModel.uiState.value.deleteDialog!!
        assertTrue(dialog.isReferenced)
        assertEquals(2, dialog.productCount)
        assertEquals(1, dialog.usage!!.variantReferenceCount)
        assertFalse(dialog.confirmingDetach)
    }

    @Test
    fun repeatedDeleteRequests_doNotOpenSecondDialog() = runTest(scheduler) {
        viewModel.requestDelete(record("model-1"))
        viewModel.requestDelete(record("model-2"))
        advanceUntilIdle()

        assertEquals("model-1", viewModel.uiState.value.deleteDialog?.model?.id)
    }

    @Test
    fun confirmDelete_removesModelAndClosesDialog() = runTest(scheduler) {
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()

        viewModel.confirmDelete()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.deleteDialog)
        assertEquals(listOf("model-2"), state.models.map { it.id })
        assertTrue(state.message!!.contains("已删除"))
    }

    @Test
    fun requestDetachDelete_requiresSecondConfirmationAndDeletesNothingYet() = runTest(scheduler) {
        repository.setReferences("model-1", listOf(reference(productId = "p1")))
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()

        viewModel.requestDetachDelete()
        advanceUntilIdle()

        val dialog = viewModel.uiState.value.deleteDialog!!
        assertTrue(dialog.confirmingDetach)
        assertTrue(repository.detachCalls.isEmpty())
        assertTrue(repository.models.containsKey("model-1"))
    }

    @Test
    fun cancelDetachConfirm_returnsToReferenceDialogAndKeepsModel() = runTest(scheduler) {
        repository.setReferences("model-1", listOf(reference(productId = "p1")))
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()
        viewModel.requestDetachDelete()
        advanceUntilIdle()

        viewModel.cancelDetachConfirm()
        advanceUntilIdle()

        val dialog = viewModel.uiState.value.deleteDialog!!
        assertFalse(dialog.confirmingDetach)
        assertTrue(dialog.isReferenced)
        assertTrue(repository.models.containsKey("model-1"))
        assertTrue(repository.detachCalls.isEmpty())
    }

    @Test
    fun confirmDetachDelete_detachesThenDeletes() = runTest(scheduler) {
        repository.setReferences("model-1", listOf(reference(productId = "p1")))
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()
        viewModel.requestDetachDelete()
        advanceUntilIdle()

        viewModel.confirmDetachDelete()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("model-1"), repository.detachCalls)
        assertFalse(repository.models.containsKey("model-1"))
        assertNull(state.deleteDialog)
        assertTrue(state.message!!.contains("已删除"))
    }

    @Test
    fun confirmDetachDelete_whenDetachFails_keepsModelAndShowsError() = runTest(scheduler) {
        repository.setReferences("model-1", listOf(reference(productId = "p1")))
        repository.detachFailure = "解除关联失败：数据库写入异常"
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()
        viewModel.requestDetachDelete()
        advanceUntilIdle()

        viewModel.confirmDetachDelete()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(repository.models.containsKey("model-1"))
        val dialog = state.deleteDialog!!
        assertTrue(dialog.isReferenced)
        assertEquals("解除关联失败：数据库写入异常", dialog.error)
        assertFalse(dialog.working)
    }

    @Test
    fun confirmDetachDelete_whenReferencesRemain_blocksDeletion() = runTest(scheduler) {
        repository.setReferences("model-1", listOf(reference(productId = "p1")))
        repository.referencesPersistAfterDetach = true
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()
        viewModel.requestDetachDelete()
        advanceUntilIdle()

        viewModel.confirmDetachDelete()
        advanceUntilIdle()

        assertTrue(repository.models.containsKey("model-1"))
        val dialog = viewModel.uiState.value.deleteDialog!!
        assertTrue(dialog.error!!.contains("仍被 1 个商品使用"))
    }

    @Test
    fun requestDelete_whenInspectionFails_blocksDeletion() = runTest(scheduler) {
        repository.inspectionFailure = IllegalStateException("引用查询超时")

        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()

        val dialog = viewModel.uiState.value.deleteDialog!!
        assertFalse(dialog.checking)
        assertNull(dialog.usage)
        assertTrue(dialog.error!!.contains("阻止删除"))
        assertTrue(repository.models.containsKey("model-1"))
    }

    @Test
    fun confirmDelete_keepsDialogOpenWhenRepositoryReportsReferences() = runTest(scheduler) {
        // 打开弹窗时无引用，但确认时仓库看到新引用（模拟并发新增关联）
        repository.setReferences("model-1", emptyList())
        viewModel.requestDelete(record("model-1"))
        advanceUntilIdle()
        repository.setReferences("model-1", listOf(reference(productId = "p9", title = "后加的商品")))

        viewModel.confirmDelete()
        advanceUntilIdle()

        assertTrue(repository.models.containsKey("model-1"))
        val dialog = viewModel.uiState.value.deleteDialog!!
        assertTrue(dialog.isReferenced)
        assertEquals("后加的商品", dialog.usage!!.references.single().productTitle)
    }

    @Test
    fun usageCounts_areExposedForListHints() = runTest(scheduler) {
        repository.setReferences("model-1", listOf(reference(productId = "p1")))
        repository.setReferences(
            "model-2",
            listOf(reference(productId = "p1"), reference(productId = "p2"))
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.usageCountOf("model-1"))
        assertEquals(2, state.usageCountOf("model-2"))
        assertEquals(0, state.usageCountOf("model-3"))
    }

    /* ------------------------------------------------------------------ */

    private fun record(id: String) = ModelRecord(
        id = id,
        displayName = "模型 $id",
        storedFileName = "$id.glb",
        format = ModelFormat.GLB,
        sizeBytes = 12L,
        source = ModelSource.IMPORT,
        category = "未分类",
        tags = emptyList(),
        createdAt = 0L,
        updatedAt = 0L,
        lastOpenedAt = null,
        originUrl = null,
        note = null,
        favorite = false,
        importWarning = null
    )

    private fun reference(
        productId: String,
        title: String = "商品 $productId",
        variantId: String? = null,
        isPrimary: Boolean = false
    ) = ModelReference(
        productId = productId,
        productTitle = title,
        brand = null,
        platformLabel = "淘宝",
        variantId = variantId,
        variantLabel = if (variantId == null) null else "颜色:黑",
        variantSku = variantId,
        isPrimary = isPrimary
    )
}

/**
 * 可编程的模型仓库替身。
 *
 * 它**模拟**真实仓库的删除语义：有引用则拦截、解绑失败则中止、解绑后仍残留引用则不删。
 * 真实语义的正确性由 `DefaultModelRepositoryDeletionTest` 验证，这里只验证 UI 状态机。
 */
private class FakeLibraryModelRepository(initial: List<ModelRecord>) : ModelRepository {

    val models = LinkedHashMap<String, ModelRecord>()
    private val modelState = MutableStateFlow<List<ModelRecord>>(emptyList())
    private val usage = mutableMapOf<String, List<ModelReference>>()
    private val counts = MutableStateFlow<Map<String, Int>>(emptyMap())

    var detachFailure: String? = null
    var referencesPersistAfterDetach = false
    var inspectionFailure: RuntimeException? = null
    val detachCalls = mutableListOf<String>()

    init {
        initial.forEach { models[it.id] = it }
        modelState.value = models.values.toList()
    }

    fun setReferences(modelId: String, references: List<ModelReference>) {
        usage[modelId] = references
        counts.value = usage.mapValues { entry -> entry.value.map { it.productId }.distinct().size }
            .filterValues { it > 0 }
    }

    override fun observeModels(query: String, category: String?): Flow<List<ModelRecord>> = modelState

    override fun observeCategories(): Flow<List<String>> = flowOf(emptyList())

    override fun observeUsageCounts(): Flow<Map<String, Int>> = counts

    override suspend fun inspectUsage(modelId: String): ModelUsage {
        inspectionFailure?.let { throw it }
        return ModelUsage(modelId, usage[modelId].orEmpty())
    }

    override suspend fun delete(id: String): ModelDeleteResult {
        val current = ModelUsage(id, usage[id].orEmpty())
        if (current.isReferenced) {
            return ModelDeleteResult.BlockedByReferences(current)
        }
        models.remove(id)
        modelState.value = models.values.toList()
        return ModelDeleteResult.Deleted
    }

    override suspend fun detachAndDelete(id: String): ModelDeleteResult {
        detachCalls += id
        detachFailure?.let {
            return ModelDeleteResult.DetachFailed(ModelUsage(id, usage[id].orEmpty()), it)
        }
        if (referencesPersistAfterDetach) {
            return ModelDeleteResult.BlockedByReferences(ModelUsage(id, usage[id].orEmpty()))
        }
        usage.remove(id)
        counts.value = usage.mapValues { entry -> entry.value.map { it.productId }.distinct().size }
            .filterValues { it > 0 }
        return delete(id)
    }

    override suspend fun deleteAll(): ModelBulkDeleteResult = ModelBulkDeleteResult(deleted = 0)

    /* ---------------------------- 测试不使用 ---------------------------- */

    override fun observeRecent(limit: Int): Flow<List<ModelRecord>> = modelState

    override fun observeStats(): Flow<LibraryStats> = TODO("测试未使用")

    override suspend fun get(id: String): ModelRecord? = models[id]

    override suspend fun importFromUri(uri: Uri): ModelSaveResult = TODO("测试未使用")

    override suspend fun createDemoModel(shape: DemoModelFactory.DemoShape): ModelSaveResult =
        TODO("测试未使用")

    override suspend fun importBundledAsset(
        assetPath: String,
        displayName: String,
        category: String,
        note: String,
        orientation: String?
    ): ModelSaveResult = TODO("测试未使用")

    override suspend fun saveDownloadedFile(
        file: File,
        displayName: String,
        source: ModelSource,
        originUrl: String?,
        note: String?,
        category: String,
        orientation: String?
    ): ModelSaveResult = TODO("测试未使用")

    override suspend fun markOpened(id: String) = Unit

    override suspend fun setFavorite(id: String, favorite: Boolean) = Unit

    override suspend fun setCategory(id: String, category: String) = Unit

    override suspend fun setOrientation(id: String, orientation: String?) = Unit

    override suspend fun cleanupOrphans(): OrphanReport = OrphanReport(0, 0, 0)

    override suspend fun ensureSeeded(): Int = 0

    override suspend fun ensureBundledImported(): Int = 0

    override fun modelUrl(record: ModelRecord): String = "appassets:///models/${record.storedFileName}"

    override suspend fun libraryDirectorySize(): Long = 0L
}
