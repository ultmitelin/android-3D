package com.example.a3dcompare.data.model

import android.net.Uri
import com.example.a3dcompare.core.AppDispatchers
import com.example.a3dcompare.data.db.ModelDao
import com.example.a3dcompare.data.db.ModelEntity
import com.example.a3dcompare.data.db.ModelLifecycleDao
import com.example.a3dcompare.data.files.BundledModels
import com.example.a3dcompare.data.files.DemoModelFactory
import com.example.a3dcompare.data.files.ModelExportSave
import com.example.a3dcompare.data.files.ModelFileGateway
import com.example.a3dcompare.data.files.ModelFileStore
import com.example.a3dcompare.data.files.ModelValidator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * [ModelRepository] 的默认实现。
 *
 * 一致性策略：
 *  1. 写入：先落文件 -> 校验 -> 再写数据库；任一步失败都会回滚已写入的文件；
 *  2. 删除：先过一个原子判据「没有任何商品/SKU 引用」-> 删记录 -> 删文件；
 *     文件删不掉就把记录写回，保留数据而不是留下孤儿状态；
 *  3. 引用保护：删除入口统一在仓库层，任何 UI / ViewModel 都无法绕过；
 *  4. 修复：cleanupOrphans() 双向对账，可由个人中心的「检查并清理」触发。
 *
 * 并发：所有删除路径共用一把 [deleteMutex]，因此连续点击、批量删除与单删不会互相穿插；
 * 引用关系的新增（Commerce 侧）靠 [ModelLifecycleDao.deleteIfUnreferenced] 的单条 SQL
 * 在 SQLite 内部原子判定，不存在「检查完才发现又有引用」的窗口。
 */
class DefaultModelRepository(
    private val dao: ModelDao,
    private val lifecycleDao: ModelLifecycleDao,
    private val fileStore: ModelFileGateway,
    private val dispatchers: AppDispatchers,
    /** 商品侧引用查询 / 解绑端口；未接入 Commerce 时传空实现。 */
    private val referenceGateway: ModelReferenceGateway = EmptyModelReferenceGateway,
    /** 打开 assets 中的文件；首次启动播种内置模型时使用。 */
    private val assetOpener: (String) -> java.io.InputStream? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) : ModelRepository {

    /** 串行化所有删除路径：单删 / 解绑删除 / 批量删除 / 孤儿清理。 */
    private val deleteMutex = Mutex()

    override fun observeModels(query: String, category: String?): Flow<List<ModelRecord>> =
        dao.observeFiltered(query.trim(), category).map { list -> list.map { it.toRecord() } }

    override fun observeRecent(limit: Int): Flow<List<ModelRecord>> =
        dao.observeRecent(limit).map { list -> list.map { it.toRecord() } }

    override fun observeCategories(): Flow<List<String>> = dao.observeCategories()

    override fun observeStats(): Flow<LibraryStats> =
        combine(dao.observeCount(), dao.observeTotalBytes()) { count, bytes ->
            LibraryStats(count = count, totalBytes = bytes)
        }

    override suspend fun get(id: String): ModelRecord? = withContext(dispatchers.io) {
        dao.findById(id)?.toRecord()
    }

    override suspend fun importFromUri(uri: Uri): ModelSaveResult = withContext(dispatchers.io) {
        val format = fileStore.formatOf(uri)
            ?: return@withContext ModelSaveResult.Failure("无法识别文件类型，请选择 .glb 或 .gltf 文件")

        val copy = when (val result = fileStore.copyFromUri(uri, format)) {
            is ModelFileStore.StoredCopy.Success -> result
            is ModelFileStore.StoredCopy.Failure -> return@withContext ModelSaveResult.Failure(result.error)
        }

        val file = fileStore.fileOf(copy.storedFileName)
        val validation = ModelValidator.validate(file)
        if (!validation.valid) {
            // 校验不通过：立即清理，避免孤儿文件
            fileStore.delete(copy.storedFileName)
            return@withContext ModelSaveResult.Failure(validation.reason ?: "模型文件校验失败")
        }

        val displayName = uniqueDisplayName(copy.displayName)
        val now = clock()
        val entity = ModelEntity(
            id = UUID.randomUUID().toString(),
            displayName = displayName,
            storedFileName = copy.storedFileName,
            format = (validation.format ?: format).extension,
            sizeBytes = copy.sizeBytes,
            source = ModelSource.IMPORT.name,
            category = DEFAULT_CATEGORY,
            tags = "",
            createdAt = now,
            updatedAt = now,
            lastOpenedAt = null,
            originUrl = null,
            note = null,
            favorite = false,
            importWarning = validation.warning,
            orientation = null
        )
        insertWithRollback(entity, copy.storedFileName)
    }

    override suspend fun createDemoModel(shape: DemoModelFactory.DemoShape): ModelSaveResult =
        withContext(dispatchers.io) {
            val bytes = DemoModelFactory.build(shape)
            val copy = when (val result = fileStore.writeBytes(
                bytes = bytes,
                format = ModelFormat.GLB,
                hintName = DemoModelFactory.suggestedName(shape)
            )) {
                is ModelFileStore.StoredCopy.Success -> result
                is ModelFileStore.StoredCopy.Failure ->
                    return@withContext ModelSaveResult.Failure(result.error)
            }

            val file = fileStore.fileOf(copy.storedFileName)
            val validation = ModelValidator.validate(file)
            if (!validation.valid) {
                fileStore.delete(copy.storedFileName)
                return@withContext ModelSaveResult.Failure(validation.reason ?: "示例模型生成失败")
            }

            val now = clock()
            val entity = ModelEntity(
                id = UUID.randomUUID().toString(),
                displayName = uniqueDisplayName(copy.displayName),
                storedFileName = copy.storedFileName,
                format = ModelFormat.GLB.extension,
                sizeBytes = copy.sizeBytes,
                source = ModelSource.DEMO.name,
                category = DEMO_CATEGORY,
                tags = "示例,本地生成",
                createdAt = now,
                updatedAt = now,
                lastOpenedAt = null,
                originUrl = null,
                note = "由应用本地生成的示例几何体，用于无网络、无素材时体验对比功能",
                favorite = false,
                importWarning = null,
                orientation = null
            )
            insertWithRollback(entity, copy.storedFileName)
        }

    override suspend fun saveDownloadedFile(
        file: File,
        displayName: String,
        source: ModelSource,
        originUrl: String?,
        note: String?,
        category: String,
        orientation: String?
    ): ModelSaveResult = withContext(dispatchers.io) {
        val format = ModelFormat.fromFileName(file.name)
            ?: ModelFormat.fromFileName(displayName)
            ?: return@withContext ModelSaveResult.Failure("无法判断下载文件的格式")

        val validation = ModelValidator.validate(file)
        if (!validation.valid) {
            file.delete()
            return@withContext ModelSaveResult.Failure(validation.reason ?: "下载的文件不是有效模型")
        }

        val copy = when (val result = fileStore.adopt(file, format, displayName)) {
            is ModelFileStore.StoredCopy.Success -> result
            is ModelFileStore.StoredCopy.Failure -> return@withContext ModelSaveResult.Failure(result.error)
        }

        val now = clock()
        val resolvedName = uniqueDisplayName(copy.displayName.ifBlank { displayName })
        val entity = ModelEntity(
            id = UUID.randomUUID().toString(),
            displayName = resolvedName,
            storedFileName = copy.storedFileName,
            format = format.extension,
            sizeBytes = copy.sizeBytes,
            source = source.name,
            category = category,
            tags = "",
            createdAt = now,
            updatedAt = now,
            lastOpenedAt = null,
            originUrl = originUrl,
            note = note,
            favorite = false,
            importWarning = validation.warning,
            orientation = ModelOrientation.sanitize(orientation)
        )
        insertWithRollback(entity, copy.storedFileName)
    }

    override suspend fun importBundledAsset(
        assetPath: String,
        displayName: String,
        category: String,
        note: String,
        orientation: String?
    ): ModelSaveResult = withContext(dispatchers.io) {
        val copy = try {
            val input = assetOpener(assetPath)
                ?: return@withContext ModelSaveResult.Failure("内置模型缺失：$assetPath")
            input.use { stream ->
                fileStore.copyFromStream(
                    input = stream,
                    format = BundledModels.format,
                    hintName = displayName
                )
            }
        } catch (error: Exception) {
            return@withContext ModelSaveResult.Failure("读取内置模型失败：${error.message}")
        }

        val stored = when (copy) {
            is ModelFileStore.StoredCopy.Success -> copy
            is ModelFileStore.StoredCopy.Failure ->
                return@withContext ModelSaveResult.Failure(copy.error)
        }

        // 内置模型同样走校验：万一 assets 里的文件被换成了损坏版本，
        // 也应该在入库前发现，而不是等 WebView 渲染失败。
        val file = fileStore.fileOf(stored.storedFileName)
        val validation = ModelValidator.validate(file)
        if (!validation.valid) {
            fileStore.delete(stored.storedFileName)
            return@withContext ModelSaveResult.Failure(
                validation.reason ?: "内置模型校验失败：$assetPath"
            )
        }

        val now = clock()
        val entity = ModelEntity(
            id = UUID.randomUUID().toString(),
            displayName = uniqueDisplayName(displayName),
            storedFileName = stored.storedFileName,
            format = (validation.format ?: BundledModels.format).extension,
            sizeBytes = stored.sizeBytes,
            source = ModelSource.BUNDLED.name,
            category = category,
            tags = "内置",
            createdAt = now,
            updatedAt = now,
            lastOpenedAt = null,
            originUrl = null,
            note = note,
            favorite = false,
            importWarning = validation.warning,
            orientation = ModelOrientation.sanitize(orientation)
        )
        insertWithRollback(entity, stored.storedFileName)
    }

    override suspend fun markOpened(id: String) = withContext(dispatchers.io) {
        dao.markOpened(id, clock())
        Unit
    }

    override suspend fun setFavorite(id: String, favorite: Boolean) = withContext(dispatchers.io) {
        dao.setFavorite(id, favorite, clock())
        Unit
    }

    override suspend fun setCategory(id: String, category: String) = withContext(dispatchers.io) {
        val value = category.trim().ifBlank { DEFAULT_CATEGORY }
        dao.setCategory(id, value, clock())
        Unit
    }

    override suspend fun setOrientation(id: String, orientation: String?) = withContext(dispatchers.io) {
        dao.setOrientation(id, ModelOrientation.sanitize(orientation), clock())
        Unit
    }

    override fun observeUsageCounts(): Flow<Map<String, Int>> = referenceGateway.observeUsageCounts()

    override suspend fun inspectUsage(modelId: String): ModelUsage = withContext(dispatchers.io) {
        currentUsage(modelId)
    }

    override suspend fun delete(id: String): ModelDeleteResult = withContext(dispatchers.io) {
        deleteMutex.withLock { deleteLocked(id) }
    }

    override suspend fun detachAndDelete(id: String): ModelDeleteResult =
        withContext(dispatchers.io) {
            deleteMutex.withLock {
                // 1) 每次都重新读库，绝不使用弹窗打开时的快照
                val usage = currentUsage(id)
                if (usage.isReferenced) {
                    // 2) 先解除关联；失败则整体中止，模型与商品数据均不变
                    val detachError = referenceGateway.detachAll(id)
                    if (detachError != null) {
                        return@withLock ModelDeleteResult.DetachFailed(currentUsage(id), detachError)
                    }
                    // 3) 解绑后再次校验（可能有并发新增的引用）
                    val remaining = currentUsage(id)
                    if (remaining.isReferenced) {
                        return@withLock ModelDeleteResult.BlockedByReferences(remaining)
                    }
                }
                deleteLocked(id)
            }
        }

    override suspend fun deleteAll(): ModelBulkDeleteResult = withContext(dispatchers.io) {
        deleteMutex.withLock {
            var deleted = 0
            val skipped = mutableListOf<ModelRecord>()
            val failed = mutableListOf<ModelRecord>()

            for (entity in dao.listAll()) {
                when (deleteLocked(entity.id)) {
                    is ModelDeleteResult.Deleted -> deleted++
                    is ModelDeleteResult.BlockedByReferences -> skipped += entity.toRecord()
                    is ModelDeleteResult.FileDeleteFailed -> failed += entity.toRecord()
                    // 批量删除不做解绑：遇到引用直接跳过（避免一次误操作把多个商品的主模型清空）
                    is ModelDeleteResult.DetachFailed -> skipped += entity.toRecord()
                }
            }

            ModelBulkDeleteResult(
                deleted = deleted,
                skippedReferenced = skipped,
                failedFileDeletes = failed
            )
        }
    }

    override suspend fun cleanupOrphans(): OrphanReport = withContext(dispatchers.io) {
        deleteMutex.withLock {
            val records = dao.listAll()
            val knownNames = records.map { it.storedFileName }.toSet()
            val storedNames = fileStore.listStoredNames()

            var deletedFiles = 0
            var freedBytes = 0L
            // 只删「没有任何记录指向」的文件：这类文件不可能被商品关联，删除是安全的
            for (name in storedNames - knownNames) {
                val size = fileStore.sizeOf(name)
                if (fileStore.delete(name)) {
                    deletedFiles++
                    freedBytes += size
                }
            }

            var deletedRecords = 0
            var retainedReferenced = 0
            for (entity in records) {
                if (entity.storedFileName in storedNames) {
                    continue
                }
                // 文件已丢失的记录，若仍被商品引用则保留，否则商品会指向一条凭空消失的记录
                if (lifecycleDao.countReferences(entity.id) > 0) {
                    retainedReferenced++
                    continue
                }
                if (lifecycleDao.deleteIfUnreferenced(entity.id) > 0) {
                    deletedRecords++
                }
            }

            OrphanReport(
                deletedFiles = deletedFiles,
                deletedRecords = deletedRecords,
                freedBytes = freedBytes,
                retainedReferencedRecords = retainedReferenced
            )
        }
    }

    /* ---------------------------- 删除实现 ---------------------------- */

    /**
     * 带引用保护的删除（调用方必须已持有 [deleteMutex]）。
     *
     * 顺序刻意是「先原子删记录，再删文件」：
     *  · 记录删除语句自带了 `NOT EXISTS (引用)` 判据，仍有引用时影响行数为 0，
     *    此时**一个字节的文件都不会被动到**；
     *  · 文件删不掉时把记录写回去，保持「文件还在 ⇒ 记录还在」的一致性；
     *  · 即使写回失败，最坏结果也只是多一个孤儿文件，可由 cleanupOrphans() 安全回收。
     */
    private suspend fun deleteLocked(id: String): ModelDeleteResult {
        val entity = dao.findById(id) ?: return ModelDeleteResult.Deleted

        val removed = lifecycleDao.deleteIfUnreferenced(id)
        if (removed <= 0) {
            // 记录还在 => 检查期间出现了新引用（或数据库拒绝删除），不允许动文件
            val stillExists = dao.findById(id) != null
            return if (stillExists) {
                ModelDeleteResult.BlockedByReferences(currentUsage(id))
            } else {
                ModelDeleteResult.Deleted
            }
        }

        if (!fileStore.delete(entity.storedFileName)) {
            // 回滚记录：宁可报错保留数据，也不允许「记录没了文件还在且用户以为删掉了」
            val restored = runCatching { dao.upsert(entity) }.isSuccess
            return ModelDeleteResult.FileDeleteFailed(
                if (restored) {
                    "模型文件被占用或不可写，记录已保留（${entity.displayName}）"
                } else {
                    "模型文件删除失败，且记录回写也失败；残留文件会在下次「检查并清理」时回收" +
                        "（${entity.displayName}）"
                }
            )
        }
        return ModelDeleteResult.Deleted
    }

    /** 读取最新引用快照；网关异常时降级为「没有引用」会让保护失效，因此必须向上抛。 */
    private suspend fun currentUsage(modelId: String): ModelUsage =
        ModelUsage(modelId = modelId, references = referenceGateway.referencesOf(modelId))

    override suspend fun ensureSeeded(): Int = withContext(dispatchers.io) {
        if (dao.listAll().isNotEmpty()) {
            return@withContext 0
        }

        // 1) 优先播种随 APK 发布的真实模型（体积经过挑选，无需联网）。
        var created = 0
        for (entry in BundledModels.entries) {
            val result = importBundledAsset(
                assetPath = entry.assetPath,
                displayName = entry.displayName,
                category = entry.category,
                note = entry.note,
                orientation = BundledModels.orientationOf(entry)
            )
            if (result is ModelSaveResult.Success) {
                created++
            }
        }

        // 2) 兵底：内置模型全不可用（例如被人从 assets 里删了）时，
        //    仍然生成程序化几何体，保证对比页开箱可用而不是一片空白。
        if (created == 0) {
            for (shape in DemoModelFactory.DemoShape.entries) {
                if (createDemoModel(shape) is ModelSaveResult.Success) {
                    created++
                }
            }
        }
        created
    }

    override suspend fun ensureBundledImported(): Int = withContext(dispatchers.io) {
        // 按显示名判定是否已导入：内置模型的命名是稳定的，
        // 用名字比用 asset 路径更适合「记录已存在」这种语义。
        val existingNames = dao.listAll().map { it.displayName }.toMutableSet()
        var created = 0
        for (entry in BundledModels.entries) {
            if (entry.displayName in existingNames) {
                continue
            }
            val result = importBundledAsset(
                assetPath = entry.assetPath,
                displayName = entry.displayName,
                category = entry.category,
                note = entry.note,
                orientation = BundledModels.orientationOf(entry)
            )
            if (result is ModelSaveResult.Success) {
                existingNames += result.record.displayName
                created++
            }
        }
        created
    }

    override fun modelUrl(record: ModelRecord): String =
        fileStore.buildModelUrl(record.storedFileName)

    override suspend fun libraryDirectorySize(): Long = withContext(dispatchers.io) {
        fileStore.directorySizeBytes()
    }

    override suspend fun exportTo(record: ModelRecord): ModelExportResult =
        withContext(dispatchers.io) {
            // 以数据库里的最新记录为准，避免使用列表里可能过期的对象
            val entity = dao.findById(record.id)
                ?: return@withContext ModelExportResult.Failure("模型记录不存在（可能已被删除）")
            val saved = fileStore.saveToDownloads(
                storedFileName = entity.storedFileName,
                displayName = entity.displayName,
                mimeType = (ModelFormat.fromExtension(entity.format) ?: ModelFormat.GLB).mimeType
            )
            when (saved) {
                is ModelExportSave.Success -> ModelExportResult.Success(saved.relativePath)
                is ModelExportSave.Failure -> ModelExportResult.Failure(saved.error)
            }
        }

    /* ------------------------------------------------------------------ */

    private suspend fun insertWithRollback(entity: ModelEntity, storedFileName: String): ModelSaveResult {
        return try {
            dao.upsert(entity)
            ModelSaveResult.Success(entity.toRecord())
        } catch (error: Exception) {
            // 数据库写入失败：回滚文件，保持「文件 ⊆ 记录」不变量
            fileStore.delete(storedFileName)
            ModelSaveResult.Failure("保存模型记录失败：${error.message}")
        }
    }

    /** 显示名去重，避免列表里出现多个同名模型难以区分。 */
    private suspend fun uniqueDisplayName(candidate: String): String {
        val base = candidate.trim().ifBlank { "未命名模型" }
        val existing = dao.listAll().map { it.displayName }.toSet()
        if (base !in existing) {
            return base
        }
        var index = 2
        while ("$base ($index)" in existing) {
            index++
        }
        return "$base ($index)"
    }

    companion object {
        const val DEMO_CATEGORY = "示例"

        /** 导入与未知来源的默认分类。 */
        const val DEFAULT_CATEGORY = "未分类"
    }
}

/* ---------------------------------------------------------------------- */
/* 实体 <-> 领域模型 映射                                                  */
/* ---------------------------------------------------------------------- */

internal fun ModelEntity.toRecord(): ModelRecord = ModelRecord(
    id = id,
    displayName = displayName,
    storedFileName = storedFileName,
    format = ModelFormat.fromExtension(format) ?: ModelFormat.GLB,
    sizeBytes = sizeBytes,
    source = ModelSource.fromName(source),
    category = category,
    tags = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() },
    createdAt = createdAt,
    updatedAt = updatedAt,
    lastOpenedAt = lastOpenedAt,
    originUrl = originUrl,
    note = note,
    favorite = favorite,
    importWarning = importWarning,
    orientation = ModelOrientation.sanitize(orientation)
)
