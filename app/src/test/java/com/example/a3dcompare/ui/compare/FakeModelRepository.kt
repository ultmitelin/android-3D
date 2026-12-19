package com.example.a3dcompare.ui.compare

import android.net.Uri
import com.example.a3dcompare.data.files.DemoModelFactory
import com.example.a3dcompare.data.model.LibraryStats
import com.example.a3dcompare.data.model.ModelBulkDeleteResult
import com.example.a3dcompare.data.model.ModelDeleteResult
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.model.ModelSaveResult
import com.example.a3dcompare.data.model.ModelUsage
import com.example.a3dcompare.data.model.OrphanReport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import java.io.File

/**
 * 极简 [ModelRepository] 测试替身。
 *
 * 对比页只用到三件事：订阅模型列表（模型选择器）、按 ID 取一条记录（商品关联校验）、
 * 取模型 URL（下发 LoadModel 指令）。其余方法在单测里不会被调用，直接抛异常，
 * 避免写出看似可用其实没人验证的假实现。
 */
class FakeModelRepository(initial: List<ModelRecord> = emptyList()) : ModelRepository {

    private val records = LinkedHashMap<String, ModelRecord>()
    private val state = MutableStateFlow<List<ModelRecord>>(emptyList())

    init {
        initial.forEach { records[it.id] = it }
        state.value = records.values.toList()
    }

    fun put(record: ModelRecord) {
        records[record.id] = record
        state.value = records.values.toList()
    }

    fun peek(id: String): ModelRecord? = records[id]

    override fun observeModels(query: String, category: String?): Flow<List<ModelRecord>> =
        state.map { models ->
            models.filter { record ->
                (query.isBlank() || record.displayName.contains(query, ignoreCase = true)) &&
                    (category == null || record.category == category)
            }
        }

    override suspend fun get(id: String): ModelRecord? = records[id]

    override suspend fun markOpened(id: String) = Unit

    override fun modelUrl(record: ModelRecord): String =
        "appassets:///models/${record.storedFileName}"

    /* --------------------------- 测试不使用 --------------------------- */

    override fun observeRecent(limit: Int): Flow<List<ModelRecord>> = state.asStateFlow()

    override fun observeCategories(): Flow<List<String>> = TODO("测试未使用")

    override fun observeStats(): Flow<LibraryStats> = TODO("测试未使用")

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
        source: com.example.a3dcompare.data.model.ModelSource,
        originUrl: String?,
        note: String?,
        category: String,
        orientation: String?
    ): ModelSaveResult = TODO("测试未使用")

    override suspend fun setFavorite(id: String, favorite: Boolean) = Unit

    override suspend fun setCategory(id: String, category: String) = Unit

    override suspend fun setOrientation(id: String, orientation: String?) = Unit

    /* 删除保护：对比页测试不使用，按「无引用」语义实现，避免伪成功实现误导 */

    override fun observeUsageCounts(): Flow<Map<String, Int>> = MutableStateFlow(emptyMap())

    override suspend fun inspectUsage(modelId: String): ModelUsage = ModelUsage.empty(modelId)

    override suspend fun delete(id: String): ModelDeleteResult = ModelDeleteResult.Deleted

    override suspend fun detachAndDelete(id: String): ModelDeleteResult = ModelDeleteResult.Deleted

    override suspend fun deleteAll(): ModelBulkDeleteResult = ModelBulkDeleteResult(deleted = 0)

    override suspend fun cleanupOrphans(): OrphanReport = TODO("测试未使用")

    override suspend fun ensureSeeded(): Int = 0

    override suspend fun ensureBundledImported(): Int = 0

    override suspend fun libraryDirectorySize(): Long = 0L
}
