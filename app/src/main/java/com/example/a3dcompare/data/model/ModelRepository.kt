package com.example.a3dcompare.data.model

import android.net.Uri
import com.example.a3dcompare.data.files.DemoModelFactory
import kotlinx.coroutines.flow.Flow
import java.io.File

/** 模型库统计信息（用于个人中心 / 首页展示）。 */
data class LibraryStats(val count: Int, val totalBytes: Long)

/** 导入 / 新建模型的结果，UI 直接据此展示成功或失败原因。 */
sealed interface ModelSaveResult {
    data class Success(val record: ModelRecord) : ModelSaveResult
    data class Failure(val message: String) : ModelSaveResult
}

/** 孤儿数据清理报告。 */
data class OrphanReport(
    val deletedFiles: Int,
    val deletedRecords: Int,
    val freedBytes: Long,
    /** 记录已无模型文件、但仍被商品引用，因此刻意保留的记录数。 */
    val retainedReferencedRecords: Int = 0
) {
    val hasChanges: Boolean get() = deletedFiles > 0 || deletedRecords > 0
}

/**
 * 删除单个模型的结果。
 *
 * 为什么不用 Boolean：删除失败有多种**完全不同**的成因，UI 必须能分别处理
 * （被引用 → 弹引用保护弹窗；解绑失败 → 提示重试；文件删不掉 → 提示记录已保留），
 * 一个 false 会把它们全部糊成「删除失败」。
 */
sealed interface ModelDeleteResult {

    /** 已删除；模型本来就不存在时同样返回它（幂等）。 */
    data object Deleted : ModelDeleteResult

    /** 仍被商品 / SKU 引用，**没有做任何修改**。 */
    data class BlockedByReferences(val usage: ModelUsage) : ModelDeleteResult

    /** 解除关联失败，模型与商品数据都没有被删除。 */
    data class DetachFailed(val usage: ModelUsage, val reason: String) : ModelDeleteResult

    /** 模型文件删除失败：数据库记录已回滚保留，避免「记录没了文件还在」的不一致。 */
    data class FileDeleteFailed(val reason: String) : ModelDeleteResult
}

/** 导出单个模型的结果。 */
sealed interface ModelExportResult {
    /** [location] 是给用户看的保存位置，例如 `Download/3DCompare/模型.glb`。 */
    data class Success(val location: String) : ModelExportResult

    data class Failure(val message: String) : ModelExportResult
}

/** 批量删除（「清空模型库」）的结果：被引用的模型一律跳过，不做任何修改。 */
data class ModelBulkDeleteResult(
    val deleted: Int,
    val skippedReferenced: List<ModelRecord> = emptyList(),
    val failedFileDeletes: List<ModelRecord> = emptyList()
) {
    val skippedCount: Int get() = skippedReferenced.size
}

/**
 * 模型仓库：唯一的「元数据 + 文件」一致性边界。
 *
 * 上层（ViewModel）不允许直接操作 Room 或 filesDir，所有增删改都必须经过这里，
 * 以保证不会出现「数据库有记录但文件已丢」或「文件还在但记录已删」的孤儿状态。
 */
interface ModelRepository {

    fun observeModels(query: String = "", category: String? = null): Flow<List<ModelRecord>>

    fun observeRecent(limit: Int = 8): Flow<List<ModelRecord>>

    fun observeCategories(): Flow<List<String>>

    fun observeStats(): Flow<LibraryStats>

    suspend fun get(id: String): ModelRecord?

    /** 通过 SAF 导入 .glb/.gltf。 */
    suspend fun importFromUri(uri: Uri): ModelSaveResult

    /** 生成内置示例模型（用于首次安装的可用性兜底）。 */
    suspend fun createDemoModel(shape: DemoModelFactory.DemoShape): ModelSaveResult

    /**
     * 从 APK assets 导入一个内置真实模型（首次启动播种用）。
     *
     * 与 [createDemoModel] 的区别：这里落盘的是项目里真实的 .glb 文件，
     * 而不是代码生成的几何体。
     */
    suspend fun importBundledAsset(
        assetPath: String,
        displayName: String,
        category: String,
        note: String,
        orientation: String?
    ): ModelSaveResult

    /** 保存已下载到临时目录的模型（在线示例 / AI 生成）。 */
    suspend fun saveDownloadedFile(
        file: File,
        displayName: String,
        source: ModelSource,
        originUrl: String?,
        note: String?,
        category: String = "未分类",
        /** 引擎朝向修正值；内部会再做一次 [ModelOrientation.sanitize] 校验。 */
        orientation: String? = null
    ): ModelSaveResult

    suspend fun markOpened(id: String)

    suspend fun setFavorite(id: String, favorite: Boolean)

    /** 修改分类（模型库里的分类筛选依赖此值）。 */
    suspend fun setCategory(id: String, category: String)

    /** 单独修正朝向（部分第三方模型需要 +90° 偏航）。 */
    suspend fun setOrientation(id: String, orientation: String?)

    /**
     * 全库引用计数快照：modelId -> 引用它的商品数量。
     *
     * 模型库列表用它显示「被 N 个商品引用」，无需在 UI 层自己拼 Commerce 查询。
     */
    fun observeUsageCounts(): Flow<Map<String, Int>>

    /** 删除前的引用检查（每次调用都重新读库，绝不使用可能过期的快照）。 */
    suspend fun inspectUsage(modelId: String): ModelUsage

    /**
     * 删除模型（带引用保护）。
     *
     * 仍被商品 / SKU 引用时返回 [ModelDeleteResult.BlockedByReferences] 且**不做任何修改**；
     * 只有确认没有引用后才会真正删文件 + 删记录。
     */
    suspend fun delete(id: String): ModelDeleteResult

    /**
     * 「解除关联后删除」：先重新校验引用、再逐条解除、再次校验、最后才删文件与记录。
     *
     * 任一步失败都会中止并返回失败结果；绝不会出现「模型没了但商品还指着它」。
     */
    suspend fun detachAndDelete(id: String): ModelDeleteResult

    /** 批量删除：仍被引用的模型会被跳过并原样保留。 */
    suspend fun deleteAll(): ModelBulkDeleteResult

    /** 双向清理：删除无记录的文件、删除无文件的记录。 */
    suspend fun cleanupOrphans(): OrphanReport

    /** 首次安装时若模型库为空，写入示例模型；返回新建数量。 */
    suspend fun ensureSeeded(): Int

    /**
     * 幂等补齐内置模型：已存在同名记录则跳过。
     *
     * 用途：老版本升级后模型库已有数据，`ensureSeeded()` 会直接返回 0，
     * 新增加的内置模型就永远不会出现。这个方法让启动时可以安全地补上。
     */
    suspend fun ensureBundledImported(): Int

    fun modelUrl(record: ModelRecord): String

    suspend fun libraryDirectorySize(): Long

    /**
     * 把模型原文件导出到系统「下载」目录（不弹文件选择器）。
     *
     * 只读不改库：导出失败不会影响模型库里的记录与文件。
     */
    suspend fun exportTo(record: ModelRecord): ModelExportResult =
        ModelExportResult.Failure("当前环境不支持导出")
}
