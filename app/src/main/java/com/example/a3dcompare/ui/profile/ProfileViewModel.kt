package com.example.a3dcompare.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.a3dcompare.data.model.LibraryStats
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.settings.AppSettings
import com.example.a3dcompare.data.settings.SettingsRepository
import com.example.a3dcompare.data.showcase.ShowcaseRepository
import com.example.a3dcompare.webengine.bridge.ViewMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileUiState(
    val settings: AppSettings = AppSettings(),
    val stats: LibraryStats = LibraryStats(0, 0),
    val directoryBytes: Long = 0L,
    val busy: Boolean = false,
    /** 示例源自检中；与 busy 分开，避免和存储清理互相阻塞。 */
    val checkingSource: Boolean = false,
    val message: String? = null
)

/**
 * 个人中心 ViewModel：设置读写 + 缓存治理。
 *
 * 缓存治理策略：
 *  · 「检查并清理」调用仓库的双向对账，删除无记录的文件和无文件的记录；
 *    仍被商品引用的「无文件记录」会刻意保留，避免商品关联凭空消失；
 *  · 「清空模型库」走仓库的受保护批量删除：被商品引用的模型一律跳过并报告；
 *  · 用量统计同时给出「数据库记录体积」与「目录实际占用」，便于发现孤儿文件。
 */
class ProfileViewModel(
    private val modelRepository: ModelRepository,
    private val settingsRepository: SettingsRepository,
    private val showcaseRepository: ShowcaseRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProfileUiState())
    val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            modelRepository.observeStats().collect { stats ->
                _uiState.update { it.copy(stats = stats) }
            }
        }
        refreshStorageUsage()
    }

    fun refreshStorageUsage() {
        viewModelScope.launch {
            val bytes = modelRepository.libraryDirectorySize()
            _uiState.update { it.copy(directoryBytes = bytes) }
        }
    }

    fun saveAiConfig(baseUrl: String, token: String, modelHint: String) {
        val trimmedUrl = baseUrl.trim()
        if (trimmedUrl.isNotEmpty() && !trimmedUrl.startsWith("http://") &&
            !trimmedUrl.startsWith("https://")
        ) {
            _uiState.update { it.copy(message = "后端地址需要以 http:// 或 https:// 开头") }
            return
        }
        settingsRepository.update {
            it.copy(
                aiBaseUrl = trimmedUrl,
                aiApiKey = token.trim(),
                aiModelHint = modelHint.trim()
            )
        }
        _uiState.update { it.copy(message = "AI 服务配置已保存") }
    }

    fun clearAiConfig() {
        settingsRepository.clearAiCredentials()
        _uiState.update { it.copy(message = "已清除 AI 服务配置") }
    }

    fun saveShowcaseBase(baseUrl: String) {
        val value = baseUrl.trim()
        if (value.isNotEmpty() && !value.startsWith("http://") && !value.startsWith("https://")) {
            _uiState.update { it.copy(message = "示例源地址需要以 http:// 或 https:// 开头") }
            return
        }
        settingsRepository.update {
            it.copy(
                showcaseBaseUrl = value.ifBlank { AppSettings.DEFAULT_SHOWCASE_BASE_URL }
            )
        }
        _uiState.update { it.copy(message = "在线示例源已更新") }
    }

    fun setDefaultViewMode(mode: ViewMode) {
        settingsRepository.update { it.copy(defaultViewMode = mode.wire) }
    }

    fun setSyncByDefault(enabled: Boolean) {
        settingsRepository.update { it.copy(syncByDefault = enabled) }
    }

    /**
     * 示例源连通性自检。
     *
     * 「下载模型用不了」有四种完全不同的原因：地址错、路径不存在、网络不通、
     * 返回的不是模型。这个按钮用真实 GET（Range 0-511）取一个真实条目做判定，
     * 把结论直接告诉用户，避免只能看到笼统的「下载失败」。
     */
    fun testShowcaseSource() {
        if (_uiState.value.checkingSource) {
            return
        }
        _uiState.update { it.copy(checkingSource = true, message = null) }
        viewModelScope.launch {
            val report = showcaseRepository.probeSample()
            _uiState.update {
                it.copy(
                    checkingSource = false,
                    message = if (report.reachable) {
                        "示例源可用：${report.message}"
                    } else {
                        "示例源不可用：${report.message}"
                    }
                )
            }
        }
    }

    fun cleanupOrphans() {
        if (_uiState.value.busy) {
            return
        }
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            val report = modelRepository.cleanupOrphans()
            val usage = modelRepository.libraryDirectorySize()
            _uiState.update {
                it.copy(
                    busy = false,
                    directoryBytes = usage,
                    message = when {
                        report.hasChanges -> buildString {
                            append("清理完成：删除 ${report.deletedFiles} 个孤儿文件、")
                            append("${report.deletedRecords} 条失效记录")
                            if (report.retainedReferencedRecords > 0) {
                                append("；${report.retainedReferencedRecords} 条仍被商品引用的")
                                append("记录已保留")
                            }
                        }

                        report.retainedReferencedRecords > 0 ->
                            "检查完成：${report.retainedReferencedRecords} 条记录的文件已丢失，" +
                                "但它们仍被商品引用，已保留以免商品关联失效"

                        else -> "检查完成：文件与记录一致，无需清理"
                    }
                )
            }
        }
    }

    fun deleteAllModels() {
        if (_uiState.value.busy) {
            return
        }
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            val outcome = runCatching { modelRepository.deleteAll() }
            val usage = modelRepository.libraryDirectorySize()
            val result = outcome.getOrNull()
            _uiState.update {
                it.copy(
                    busy = false,
                    directoryBytes = usage,
                    message = if (result == null) {
                        "清空失败：${outcome.exceptionOrNull()?.message ?: "数据库异常"}，模型库未改动"
                    } else {
                        buildString {
                            append("已删除 ${result.deleted} 个模型")
                            if (result.skippedCount > 0) {
                                append("；跳过 ${result.skippedCount} 个仍被商品引用的模型")
                                append("（需在模型库中逐个解除关联后才能删除）")
                            }
                            if (result.failedFileDeletes.isNotEmpty()) {
                                append("；${result.failedFileDeletes.size} 个模型文件删除失败，记录已保留")
                            }
                        }
                    }
                )
            }
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    companion object {
        fun factory(
            repository: ModelRepository,
            settings: SettingsRepository,
            showcase: ShowcaseRepository
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { ProfileViewModel(repository, settings, showcase) }
        }
    }
}
