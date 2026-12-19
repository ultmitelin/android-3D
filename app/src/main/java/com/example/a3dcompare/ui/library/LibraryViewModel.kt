package com.example.a3dcompare.ui.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.a3dcompare.data.files.DemoModelFactory
import com.example.a3dcompare.data.model.ModelDeleteResult
import com.example.a3dcompare.data.model.ModelExportResult
import com.example.a3dcompare.data.model.ModelOrientation
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.model.ModelSaveResult
import com.example.a3dcompare.data.model.ModelUsage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 删除弹窗的状态机。
 *
 * 为什么把它放进 UI 状态而不是只在 Composable 里 `remember`：
 *  · 「先查引用、再决定弹哪种窗」是异步的，弹窗必须能表达「检查中」；
 *  · 用户连点删除时，`working` 与「弹窗已存在」双重拦截，避免并发删除同一模型。
 */
data class DeleteDialogState(
    val model: ModelRecord,
    /** 正在查询引用关系（打开瞬间的短暂状态）。 */
    val checking: Boolean = true,
    /** 最新的引用快照；null 表示尚未查到。 */
    val usage: ModelUsage? = null,
    /** 是否处于「解除关联后删除」的二次确认阶段。 */
    val confirmingDetach: Boolean = false,
    /** 正在执行删除（禁止重复点击）。 */
    val working: Boolean = false,
    val error: String? = null
) {
    val isReferenced: Boolean get() = usage?.isReferenced == true

    /** 引用该模型的商品数量。 */
    val productCount: Int get() = usage?.productCount ?: 0
}

data class LibraryUiState(
    val models: List<ModelRecord> = emptyList(),
    val categories: List<String> = emptyList(),
    val query: String = "",
    val category: String? = null,
    val importing: Boolean = false,
    /** 正在把某个模型导出到用户选择的位置（禁止重复点击导出）。 */
    val exporting: Boolean = false,
    /** 当前操作的可读描述，例如「正在导入本地文件…」。 */
    val busyLabel: String? = null,
    val message: String? = null,
    /** modelId -> 引用它的商品数量；模型库列表据此显示「被 N 个商品引用」。 */
    val usageCounts: Map<String, Int> = emptyMap(),
    /** 删除流程弹窗（普通确认 / 引用保护 / 二次确认）。 */
    val deleteDialog: DeleteDialogState? = null
) {
    val isEmpty: Boolean get() = models.isEmpty() && !importing

    /** 列表卡片上的引用提示；0 表示未被引用（保持原有删除体验）。 */
    fun usageCountOf(modelId: String): Int = usageCounts[modelId] ?: 0
}

/**
 * 模型库 ViewModel。
 *
 * 关键点：
 *  · 搜索 / 分类过滤直接下推到 SQL（LIKE + category），大数据量时不必在内存里全量过滤；
 *  · 导入只支持本地文件（SAF 多选），逐个处理并汇总结果，单个失败不影响其它文件；
 *  · 删除**不在这里做保护判断**：引用检查、解绑、删文件全部由 ModelRepository 统一裁决，
 *    这里只负责把结果显示成合适的弹窗 / 提示（否则换个入口就又能绕过保护）。
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LibraryViewModel(
    private val modelRepository: ModelRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val query = MutableStateFlow("")
    private val category = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            combine(query.debounce(180), category) { q, c -> q to c }
                .flatMapLatest { (q, c) -> modelRepository.observeModels(q, c) }
                .collect { models ->
                    _uiState.update { it.copy(models = models) }
                }
        }

        viewModelScope.launch {
            modelRepository.observeCategories().collect { categories ->
                _uiState.update { current ->
                    // 当前选中的分类被删空后自动回到「全部」
                    val selected = current.category?.takeIf { it in categories }
                    current.copy(categories = categories, category = selected)
                }
            }
        }

        // 引用计数是「模型库」的第二份事实：列表提示与删除保护读同一份数据源
        viewModelScope.launch {
            modelRepository.observeUsageCounts().collect { counts ->
                _uiState.update { it.copy(usageCounts = counts) }
            }
        }
    }

    fun setQuery(value: String) {
        query.value = value
        _uiState.update { it.copy(query = value) }
    }

    fun setCategory(value: String?) {
        category.value = value
        _uiState.update { it.copy(category = value) }
    }

    /** 批量导入 SAF 选中的本地文件。 */
    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) {
            return
        }
        _uiState.update { it.copy(importing = true, message = null, busyLabel = "正在导入本地文件…") }
        viewModelScope.launch {
            var success = 0
            val failures = mutableListOf<String>()

            for (uri in uris) {
                when (val result = modelRepository.importFromUri(uri)) {
                    is ModelSaveResult.Success -> success++
                    is ModelSaveResult.Failure -> failures += result.message
                }
            }

            val message = buildString {
                append("导入完成：成功 $success 个")
                if (failures.isNotEmpty()) {
                    append("，失败 ${failures.size} 个")
                    append("（")
                    append(failures.distinct().take(2).joinToString("；"))
                    append("）")
                }
            }

            _uiState.update {
                it.copy(importing = false, busyLabel = null, message = message)
            }
        }
    }

    /** 生成内置示例模型（无素材、无网络时也能体验对比）。 */
    fun addDemoModel(shape: DemoModelFactory.DemoShape = DemoModelFactory.DemoShape.CUBE) {
        viewModelScope.launch {
            when (val result = modelRepository.createDemoModel(shape)) {
                is ModelSaveResult.Success ->
                    _uiState.update { it.copy(message = "已添加「${result.record.displayName}」") }

                is ModelSaveResult.Failure ->
                    _uiState.update { it.copy(message = "创建失败：${result.message}") }
            }
        }
    }

    /* ------------------------------ 删除流程 ----------------------------- */

    /**
     * 用户点了删除：先查引用，再决定弹「普通确认」还是「引用保护」。
     *
     * 查询失败也必须给出可读提示，并且**不允许**在未知引用状态时删除。
     */
    fun requestDelete(record: ModelRecord) {
        if (_uiState.value.deleteDialog != null) {
            return
        }
        _uiState.update { it.copy(deleteDialog = DeleteDialogState(model = record, checking = true)) }
        viewModelScope.launch {
            val outcome = runCatching { modelRepository.inspectUsage(record.id) }
            _uiState.update { state ->
                val dialog = state.deleteDialog ?: return@update state
                if (dialog.model.id != record.id) {
                    return@update state
                }
                outcome.fold(
                    onSuccess = { usage ->
                        state.copy(deleteDialog = dialog.copy(checking = false, usage = usage))
                    },
                    onFailure = { error ->
                        state.copy(
                            deleteDialog = dialog.copy(
                                checking = false,
                                usage = null,
                                error = "无法确认引用关系，已阻止删除：${error.message ?: "未知错误"}"
                            )
                        )
                    }
                )
            }
        }
    }

    /** 未引用的模型：用户在普通弹窗里确认删除。 */
    fun confirmDelete() {
        val dialog = _uiState.value.deleteDialog ?: return
        if (dialog.working) {
            return
        }
        updateDialog(dialog.copy(working = true, error = null))
        viewModelScope.launch {
            runCatching { modelRepository.delete(dialog.model.id) }
                .fold(
                    onSuccess = { result -> applyDeleteResult(dialog.model, result) },
                    onFailure = { error ->
                        // 异常必须变成可读提示：不能让删除按钮把应用直接带崩
                        updateDialog(
                            dialog.copy(working = false, error = "删除失败：${error.readableReason()}")
                        )
                    }
                )
        }
    }

    /** 引用保护弹窗里的「解除关联后删除」：进入明确的二次确认。 */
    fun requestDetachDelete() {
        val dialog = _uiState.value.deleteDialog ?: return
        if (dialog.working) {
            return
        }
        updateDialog(dialog.copy(confirmingDetach = true, error = null))
    }

    fun cancelDetachConfirm() {
        val dialog = _uiState.value.deleteDialog ?: return
        if (dialog.working) {
            return
        }
        updateDialog(dialog.copy(confirmingDetach = false))
    }

    /** 二次确认后的真正执行：解除关联 + 删除（由仓库重新校验引用）。 */
    fun confirmDetachDelete() {
        val dialog = _uiState.value.deleteDialog ?: return
        if (dialog.working) {
            return
        }
        updateDialog(dialog.copy(working = true, confirmingDetach = false, error = null))
        viewModelScope.launch {
            runCatching { modelRepository.detachAndDelete(dialog.model.id) }
                .fold(
                    onSuccess = { result -> applyDeleteResult(dialog.model, result) },
                    onFailure = { error ->
                        updateDialog(
                            dialog.copy(
                                working = false,
                                confirmingDetach = false,
                                error = "解除关联并删除失败：${error.readableReason()}"
                            )
                        )
                    }
                )
        }
    }

    fun dismissDeleteDialog() {
        val dialog = _uiState.value.deleteDialog ?: return
        if (dialog.working) {
            return
        }
        _uiState.update { it.copy(deleteDialog = null) }
    }

    /* ------------------------------------------------------------------ */

    fun toggleFavorite(record: ModelRecord) {
        viewModelScope.launch {
            modelRepository.setFavorite(record.id, !record.favorite)
        }
    }

    /**
     * 一次性更新分类与朝向。
     *
     * 朝向为什么需要用户可改：部分第三方生成的 GLB（典型如 Tripo）默认朝向有 90° 偏差，
     * 而本地导入的模型没有任何元数据能告诉我们它歪了——只能由用户自己修。
     * 这里先做格式校验，不合法就不写库并给出可读提示。
     */
    fun applySettings(record: ModelRecord, category: String, orientation: String) {
        val newCategory = category.trim().ifBlank { record.category }
        val rawOrientation = orientation.trim()

        if (rawOrientation.isNotEmpty() && !ModelOrientation.isValid(rawOrientation)) {
            _uiState.update {
                it.copy(message = "朝向格式不正确，应形如「0deg 0deg 90deg」")
            }
            return
        }

        val sanitized = ModelOrientation.sanitize(rawOrientation)
        viewModelScope.launch {
            if (newCategory != record.category) {
                modelRepository.setCategory(record.id, newCategory)
            }
            if (sanitized != record.orientation) {
                modelRepository.setOrientation(record.id, sanitized)
            }
            _uiState.update {
                it.copy(message = "已更新「${record.displayName}」的分类与朝向")
            }
        }
    }

    /**
     * 把模型原文件导出到系统「下载」目录（不弹文件选择器）。
     *
     * 导出只读模型库、不修改任何记录；文件缺失 / 写入失败等都统一转成可读提示，
     * 不把底层异常直接抛给界面。
     */
    fun exportModel(record: ModelRecord) {
        if (_uiState.value.exporting) {
            return
        }
        _uiState.update {
            it.copy(
                exporting = true,
                message = null,
                busyLabel = "正在导出「${record.displayName}」…"
            )
        }
        viewModelScope.launch {
            val outcome = runCatching { modelRepository.exportTo(record) }
            val message = outcome.fold(
                onSuccess = { result ->
                    when (result) {
                        is ModelExportResult.Success ->
                            "已导出「${record.displayName}」到 ${result.location}"
                        is ModelExportResult.Failure -> "导出失败：${result.message}"
                    }
                },
                onFailure = { error ->
                    "导出失败：${error.readableReason()}"
                }
            )
            _uiState.update { it.copy(exporting = false, busyLabel = null, message = message) }
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    /* ------------------------------------------------------------------ */

    private fun updateDialog(state: DeleteDialogState) {
        _uiState.update { current ->
            if (current.deleteDialog?.model?.id != state.model.id) current
            else current.copy(deleteDialog = state)
        }
    }

    private fun applyDeleteResult(model: ModelRecord, result: ModelDeleteResult) {
        when (result) {
            is ModelDeleteResult.Deleted -> closeDialog("已删除「${model.displayName}」")

            is ModelDeleteResult.BlockedByReferences -> {
                // 引用在操作期间出现（或解绑后仍有残留）：保持弹窗，展示最新事实
                updateDialog(
                    DeleteDialogState(
                        model = model,
                        checking = false,
                        usage = result.usage,
                        error = "该模型仍被 ${result.usage.productCount} 个商品使用，未删除。"
                    )
                )
            }

            is ModelDeleteResult.DetachFailed -> {
                updateDialog(
                    DeleteDialogState(
                        model = model,
                        checking = false,
                        usage = result.usage,
                        error = result.reason
                    )
                )
            }

            is ModelDeleteResult.FileDeleteFailed -> {
                // 记录已回滚保留，属于「没删掉」而不是部分成功
                _uiState.update { it.copy(deleteDialog = null, message = result.reason) }
            }
        }
    }

    private fun closeDialog(message: String) {
        _uiState.update { it.copy(deleteDialog = null, message = message) }
    }

    private fun Throwable.readableReason(): String =
        message?.takeIf { it.isNotBlank() } ?: this::class.java.simpleName

    companion object {
        fun factory(repository: ModelRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { LibraryViewModel(repository) }
        }
    }
}
