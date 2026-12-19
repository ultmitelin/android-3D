package com.example.a3dcompare.data.model

import android.net.Uri
import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.db.ModelDao
import com.example.a3dcompare.data.db.ModelEntity
import com.example.a3dcompare.data.db.ModelLifecycleDao
import com.example.a3dcompare.data.files.ModelFileGateway
import com.example.a3dcompare.data.files.ModelFileStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.InputStream

/**
 * 模型删除保护的仓库层测试（纯 JVM）。
 *
 * 这些用例刻意**不经过 UI**：保护必须写在仓库层，否则换成「清空模型库」或任何新入口
 * 就又会绕过。测试直接驱动 [DefaultModelRepository] 与两个内存 DAO / 内存文件存储，
 * 覆盖引用拦截、解绑后删除、并发变化、文件删除失败回滚等场景。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultModelRepositoryDeletionTest {

    private val scheduler = TestCoroutineScheduler()
    private val workDispatcher = UnconfinedTestDispatcher(scheduler)
    private val dispatchers = object : AppDispatchers {
        override val io = workDispatcher
        override val default = workDispatcher
    }

    private lateinit var dao: FakeModelDao
    private lateinit var lifecycleDao: FakeModelLifecycleDao
    private lateinit var fileStore: FakeModelFileGateway
    private lateinit var references: FakeReferenceGateway
    private lateinit var repository: DefaultModelRepository

    @Before
    fun setUp() {
        dao = FakeModelDao()
        fileStore = FakeModelFileGateway()
        references = FakeReferenceGateway()
        lifecycleDao = FakeModelLifecycleDao(dao) { references.snapshot() }
        repository = DefaultModelRepository(
            dao = dao,
            lifecycleDao = lifecycleDao,
            fileStore = fileStore,
            dispatchers = dispatchers,
            referenceGateway = references,
            clock = { 2_000L }
        )
        addModel("model-1")
        addModel("model-2")
    }

    /* ------------------------- 1. 没有商品引用 ------------------------- */

    @Test
    fun delete_withoutReferences_removesFileAndRecord() = runTest(scheduler) {
        val result = repository.delete("model-1")

        assertEquals(ModelDeleteResult.Deleted, result)
        assertNull(dao.findById("model-1"))
        assertFalse(fileStore.has("model-1.glb"))
        // 其它模型完全不受影响
        assertTrue(fileStore.has("model-2.glb"))
        assertEquals("model-2", dao.findById("model-2")?.id)
    }

    @Test
    fun delete_isIdempotentForMissingModel() = runTest(scheduler) {
        assertEquals(ModelDeleteResult.Deleted, repository.delete("not-exist"))
        assertEquals(ModelDeleteResult.Deleted, repository.delete("model-1"))
        assertEquals(ModelDeleteResult.Deleted, repository.delete("model-1"))
    }

    /* ------------------- 2~5. 商品级 / SKU 级引用拦截 ------------------- */

    @Test
    fun delete_blockedWhenReferencedAsProductPrimaryModel() = runTest(scheduler) {
        references.set(
            "model-1",
            listOf(reference(productId = "p1", isPrimary = true))
        )

        val result = repository.delete("model-1")

        val blocked = result as ModelDeleteResult.BlockedByReferences
        assertEquals(1, blocked.usage.productCount)
        assertEquals(1, blocked.usage.primaryReferenceCount)
        assertTrue(dao.findById("model-1") != null)
        assertTrue(fileStore.has("model-1.glb"))
    }

    @Test
    fun delete_blockedWhenReferencedAsProductNonPrimaryModel() = runTest(scheduler) {
        references.set("model-1", listOf(reference(productId = "p1", isPrimary = false)))

        val result = repository.delete("model-1")

        assertTrue(result is ModelDeleteResult.BlockedByReferences)
        assertEquals(1, (result as ModelDeleteResult.BlockedByReferences).usage.references.size)
        assertTrue(dao.findById("model-1") != null)
        assertTrue(fileStore.has("model-1.glb"))
    }

    @Test
    fun delete_blockedWhenReferencedBySkuOnly() = runTest(scheduler) {
        references.set(
            "model-1",
            listOf(reference(productId = "p1", variantId = "variant-1", isPrimary = true))
        )

        val result = repository.delete("model-1")

        val blocked = result as ModelDeleteResult.BlockedByReferences
        assertEquals(1, blocked.usage.variantReferenceCount)
        assertTrue(blocked.usage.references.first().isVariantLevel)
        assertTrue(dao.findById("model-1") != null)
        assertTrue(fileStore.has("model-1.glb"))
    }

    @Test
    fun delete_blockedAndReportsEveryReferencingProduct() = runTest(scheduler) {
        references.set(
            "model-1",
            listOf(
                reference(productId = "p1", title = "商品 A", isPrimary = true),
                reference(productId = "p2", title = "商品 B"),
                // 同一商品的 SKU 级引用不应被算成第二个商品
                reference(productId = "p2", title = "商品 B", variantId = "variant-2")
            )
        )

        val result = repository.delete("model-1") as ModelDeleteResult.BlockedByReferences

        assertEquals(2, result.usage.productCount)
        assertEquals(3, result.usage.references.size)
        assertTrue(dao.findById("model-1") != null)
    }

    /* ------------------------ 3. 解除关联后删除 ------------------------ */

    @Test
    fun detachAndDelete_detachesThenDeletes() = runTest(scheduler) {
        references.set("model-1", listOf(reference(productId = "p1", isPrimary = true)))

        val result = repository.detachAndDelete("model-1")

        assertEquals(ModelDeleteResult.Deleted, result)
        assertEquals(listOf("model-1"), references.detachCalls)
        assertNull(dao.findById("model-1"))
        assertFalse(fileStore.has("model-1.glb"))
        // 只删这一个模型：另一个模型的记录与文件都还在
        assertTrue(dao.findById("model-2") != null)
        assertTrue(fileStore.has("model-2.glb"))
        // 商品侧只被「要求解除关联」，模型仓库没有删除任何商品数据的能力
        assertTrue(references.snapshot()["model-1"].isNullOrEmpty())
    }

    @Test
    fun detachAndDelete_abortsWhenDetachFails() = runTest(scheduler) {
        references.set("model-1", listOf(reference(productId = "p1")))
        references.detachError = "解除关联失败：数据库写入异常"

        val result = repository.detachAndDelete("model-1")

        val failed = result as ModelDeleteResult.DetachFailed
        assertEquals("解除关联失败：数据库写入异常", failed.reason)
        assertTrue(dao.findById("model-1") != null)
        assertTrue(fileStore.has("model-1.glb"))
    }

    @Test
    fun detachAndDelete_abortsWhenReferencesRemainAfterDetach() = runTest(scheduler) {
        references.set("model-1", listOf(reference(productId = "p1")))
        // 模拟解绑后又出现（或被并发创建）了新引用
        references.keepReferencesOnDetach = true

        val result = repository.detachAndDelete("model-1")

        val blocked = result as ModelDeleteResult.BlockedByReferences
        assertEquals(1, blocked.usage.productCount)
        assertTrue(dao.findById("model-1") != null)
        assertTrue(fileStore.has("model-1.glb"))
    }

    @Test
    fun detachAndDelete_isIdempotentWhenModelAlreadyGone() = runTest(scheduler) {
        val result = repository.detachAndDelete("not-exist")

        assertEquals(ModelDeleteResult.Deleted, result)
        assertTrue(references.detachCalls.isEmpty())
    }

    /* ---------------------- 4. 并发 / 过期数据 ------------------------- */

    @Test
    fun delete_rechecksReferencesRightBeforeDeleting() = runTest(scheduler) {
        // 打开弹窗时没有引用（旧快照）
        assertFalse(repository.inspectUsage("model-1").isReferenced)

        // 真正的删除动作发生前，商品把它关联上了
        lifecycleDao.onBeforeDelete = {
            references.set("model-1", listOf(reference(productId = "p9", title = "后加的商品")))
        }

        val result = repository.delete("model-1")

        val blocked = result as ModelDeleteResult.BlockedByReferences
        assertEquals("后加的商品", blocked.usage.references.first().productTitle)
        assertTrue(dao.findById("model-1") != null)
        assertTrue(fileStore.has("model-1.glb"))
    }

    @Test
    fun delete_afterProductRemoved_isAllowedAgain() = runTest(scheduler) {
        references.set("model-1", listOf(reference(productId = "p1")))
        assertTrue(repository.delete("model-1") is ModelDeleteResult.BlockedByReferences)

        // 商品被删除 → 关联随之消失（商品侧行为已由 Commerce 测试覆盖）
        references.set("model-1", emptyList())

        assertEquals(ModelDeleteResult.Deleted, repository.delete("model-1"))
        assertNull(dao.findById("model-1"))
    }

    /* --------------------------- 5. 文件安全 -------------------------- */

    @Test
    fun delete_restoresRecordWhenFileDeletionFails() = runTest(scheduler) {
        fileStore.failDeletes.add("model-1.glb")

        val result = repository.delete("model-1")

        assertTrue(result is ModelDeleteResult.FileDeleteFailed)
        // 记录被写回：不会出现「记录没了、文件还在」的不一致
        assertTrue(dao.findById("model-1") != null)
        assertTrue(fileStore.has("model-1.glb"))
        assertTrue(fileStore.has("model-2.glb"))
    }

    @Test
    fun delete_neverTouchesOtherModelFiles() = runTest(scheduler) {
        val before = fileStore.snapshot()

        repository.delete("model-1")

        assertFalse(fileStore.has("model-1.glb"))
        assertEquals(before.keys - "model-1.glb", fileStore.snapshot().keys)
    }

    /* --------------------------- 6. 批量删除 -------------------------- */

    @Test
    fun deleteAll_skipsReferencedModelsAndDeletesTheRest() = runTest(scheduler) {
        addModel("model-3")
        references.set("model-2", listOf(reference(productId = "p1")))

        val result = repository.deleteAll()

        assertEquals(2, result.deleted)
        assertEquals(listOf("model-2"), result.skippedReferenced.map { it.id })
        assertTrue(dao.findById("model-2") != null)
        assertTrue(fileStore.has("model-2.glb"))
        assertNull(dao.findById("model-1"))
        assertNull(dao.findById("model-3"))
        assertFalse(fileStore.has("model-1.glb"))
        assertFalse(fileStore.has("model-3.glb"))
    }

    /* ------------------------- 7. 孤儿清理保护 ------------------------ */

    @Test
    fun cleanupOrphans_deletesFilesNobodyReferences() = runTest(scheduler) {
        fileStore.put("stranger.glb", "orphan")

        val report = repository.cleanupOrphans()

        assertEquals(1, report.deletedFiles)
        assertFalse(fileStore.has("stranger.glb"))
        assertTrue(fileStore.has("model-1.glb"))
    }

    @Test
    fun cleanupOrphans_keepsReferencedRecordWhoseFileIsMissing() = runTest(scheduler) {
        fileStore.remove("model-1.glb")
        references.set("model-1", listOf(reference(productId = "p1", isPrimary = true)))

        val report = repository.cleanupOrphans()

        assertEquals(0, report.deletedRecords)
        assertEquals(1, report.retainedReferencedRecords)
        assertTrue(dao.findById("model-1") != null)
    }

    @Test
    fun cleanupOrphans_deletesUnreferencedRecordWhoseFileIsMissing() = runTest(scheduler) {
        fileStore.remove("model-1.glb")

        val report = repository.cleanupOrphans()

        assertEquals(1, report.deletedRecords)
        assertNull(dao.findById("model-1"))
        // 文件仍在的模型不会被误删
        assertTrue(dao.findById("model-2") != null)
    }

    /* ------------------------------------------------------------------ */

    private fun addModel(id: String) {
        val record = ModelRecord(
            id = id,
            displayName = "模型 $id",
            storedFileName = "$id.glb",
            format = ModelFormat.GLB,
            sizeBytes = 12L,
            source = ModelSource.IMPORT,
            category = "未分类",
            tags = emptyList(),
            createdAt = 1_000L,
            updatedAt = 1_000L,
            lastOpenedAt = null,
            originUrl = null,
            note = null,
            favorite = false,
            importWarning = null
        )
        dao.put(record.toEntity())
        fileStore.put(record.storedFileName, "GLB-$id")
    }

    private fun reference(
        productId: String,
        title: String = "商品 $productId",
        variantId: String? = null,
        isPrimary: Boolean = false
    ) = ModelReference(
        productId = productId,
        productTitle = title,
        brand = "品牌",
        platformLabel = "淘宝",
        variantId = variantId,
        variantLabel = if (variantId == null) null else "颜色:黑",
        variantSku = variantId,
        isPrimary = isPrimary
    )

    private fun ModelRecord.toEntity() = ModelEntity(
        id = id,
        displayName = displayName,
        storedFileName = storedFileName,
        format = format.extension,
        sizeBytes = sizeBytes,
        source = source.name,
        category = category,
        tags = tags.joinToString(","),
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastOpenedAt = lastOpenedAt,
        originUrl = originUrl,
        note = note,
        favorite = favorite,
        importWarning = importWarning,
        orientation = orientation
    )
}

/* ---------------------------------------------------------------------- */
/* 内存替身                                                                */
/* ---------------------------------------------------------------------- */

/** 内存 ModelDao：用真实实体存储，避免测试里另造一套模型语义。 */
private class FakeModelDao : ModelDao {

    private val records = LinkedHashMap<String, ModelEntity>()

    fun put(entity: ModelEntity) {
        records[entity.id] = entity
    }

    fun remove(id: String): ModelEntity? = records.remove(id)

    override fun observeAll(): Flow<List<ModelEntity>> = MutableStateFlow(records.values.toList())

    override fun observeFiltered(query: String, category: String?): Flow<List<ModelEntity>> =
        MutableStateFlow(
            records.values.filter {
                (category == null || it.category == category) &&
                    (query.isBlank() || it.displayName.contains(query))
            }
        )

    override suspend fun findById(id: String): ModelEntity? = records[id]

    override fun observeById(id: String): Flow<ModelEntity?> = MutableStateFlow(records[id])

    override fun observeRecent(limit: Int): Flow<List<ModelEntity>> =
        MutableStateFlow(records.values.filter { it.lastOpenedAt != null }.take(limit))

    override fun observeNewest(limit: Int): Flow<List<ModelEntity>> =
        MutableStateFlow(records.values.take(limit))

    override suspend fun listAll(): List<ModelEntity> = records.values.toList()

    override fun observeCount(): Flow<Int> = MutableStateFlow(records.size)

    override fun observeTotalBytes(): Flow<Long> = MutableStateFlow(records.values.sumOf { it.sizeBytes })

    override fun observeCategories(): Flow<List<String>> =
        MutableStateFlow(records.values.map { it.category }.distinct())

    override suspend fun upsert(entity: ModelEntity) {
        records[entity.id] = entity
    }

    override suspend fun update(entity: ModelEntity) {
        records[entity.id] = entity
    }

    override suspend fun markOpened(id: String, timestamp: Long) {
        records[id]?.let { records[id] = it.copy(lastOpenedAt = timestamp) }
    }

    override suspend fun setFavorite(id: String, favorite: Boolean, timestamp: Long) {
        records[id]?.let { records[id] = it.copy(favorite = favorite, updatedAt = timestamp) }
    }

    override suspend fun setCategory(id: String, category: String, timestamp: Long) {
        records[id]?.let { records[id] = it.copy(category = category, updatedAt = timestamp) }
    }

    override suspend fun setOrientation(id: String, orientation: String?, timestamp: Long) {
        records[id]?.let { records[id] = it.copy(orientation = orientation, updatedAt = timestamp) }
    }

    override suspend fun deleteById(id: String) {
        records.remove(id)
    }

    override suspend fun deleteAll() {
        records.clear()
    }
}

/**
 * 内存 ModelLifecycleDao。
 *
 * `deleteIfUnreferenced` 的语义与真实 SQL 一致：仍有引用时返回 0 且不动数据。
 */
private class FakeModelLifecycleDao(
    private val store: FakeModelDao,
    private val references: () -> Map<String, List<ModelReference>>
) : ModelLifecycleDao {

    /** 用于模拟「检查与删除之间引用关系发生变化」。 */
    var onBeforeDelete: (() -> Unit)? = null

    override suspend fun countReferences(modelId: String): Int =
        references()[modelId]?.size ?: 0

    override suspend fun deleteIfUnreferenced(id: String): Int {
        onBeforeDelete?.invoke()
        if (countReferences(id) > 0) {
            return 0
        }
        return if (store.remove(id) != null) 1 else 0
    }
}

/** 内存 ModelFileGateway：可注入「删除失败」，并记录文件内容以便确认没误删别的模型。 */
private class FakeModelFileGateway : ModelFileGateway {

    private val files = LinkedHashMap<String, String>()

    val failDeletes = mutableSetOf<String>()

    fun put(name: String, content: String) {
        files[name] = content
    }

    fun has(name: String): Boolean = files.containsKey(name)

    fun remove(name: String) {
        files.remove(name)
    }

    fun snapshot(): Map<String, String> = files.toMap()

    override fun fileOf(storedFileName: String): File = File(storedFileName)

    override fun formatOf(uri: Uri): ModelFormat? = null

    override fun copyFromUri(uri: Uri, format: ModelFormat): ModelFileStore.StoredCopy =
        ModelFileStore.StoredCopy.Failure("测试未使用")

    override fun writeBytes(
        bytes: ByteArray,
        format: ModelFormat,
        hintName: String?
    ): ModelFileStore.StoredCopy = ModelFileStore.StoredCopy.Failure("测试未使用")

    override fun copyFromStream(
        input: InputStream,
        format: ModelFormat,
        hintName: String?
    ): ModelFileStore.StoredCopy = ModelFileStore.StoredCopy.Failure("测试未使用")

    override fun adopt(
        file: File,
        format: ModelFormat,
        hintName: String?
    ): ModelFileStore.StoredCopy = ModelFileStore.StoredCopy.Failure("测试未使用")

    override fun delete(storedFileName: String): Boolean {
        if (storedFileName in failDeletes) {
            return false
        }
        files.remove(storedFileName)
        return true
    }

    override fun listStoredNames(): Set<String> = files.keys.toSet()

    override fun sizeOf(storedFileName: String): Long =
        files[storedFileName]?.length?.toLong() ?: 0L

    override fun buildModelUrl(storedFileName: String): String = "appassets:///models/$storedFileName"

    override fun directorySizeBytes(): Long = files.values.sumOf { it.length.toLong() }
}

/** 可编程的引用端口：能模拟解绑失败、解绑后仍有残留、引用只读一次等情况。 */
private class FakeReferenceGateway : ModelReferenceGateway {

    private val references = LinkedHashMap<String, List<ModelReference>>()
    private val counts = MutableStateFlow<Map<String, Int>>(emptyMap())

    var detachError: String? = null

    /** true 时 detachAll 成功返回但不真正移除引用（模拟解绑后仍有残留）。 */
    var keepReferencesOnDetach = false

    val detachCalls = mutableListOf<String>()

    fun set(modelId: String, refs: List<ModelReference>) {
        references[modelId] = refs
        counts.value = references.mapValues { entry ->
            entry.value.map { it.productId }.distinct().size
        }.filterValues { it > 0 }
    }

    fun snapshot(): Map<String, List<ModelReference>> = references.toMap()

    override fun observeUsageCounts(): Flow<Map<String, Int>> = counts

    override suspend fun referencesOf(modelId: String): List<ModelReference> =
        references[modelId].orEmpty()

    override suspend fun detachAll(modelId: String): String? {
        detachCalls += modelId
        detachError?.let { return it }
        if (!keepReferencesOnDetach) {
            references[modelId] = emptyList()
            counts.value = references.mapValues { entry ->
                entry.value.map { it.productId }.distinct().size
            }.filterValues { it > 0 }
        }
        return null
    }
}
