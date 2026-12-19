package com.example.a3dcompare.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.a3dcompare.data.model.LibraryStats
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.model.ModelSaveResult
import com.example.a3dcompare.data.showcase.ShowcaseItem
import com.example.a3dcompare.data.showcase.ShowcaseRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val recent: List<ModelRecord> = emptyList(),
    val stats: LibraryStats = LibraryStats(0, 0),
    val showcase: List<ShowcaseItem> = emptyList(),
    val showcaseError: String? = null,
    val loadingCatalog: Boolean = true,
    val installingId: String? = null,
    val installProgress: Float = 0f,
    /** 已下载字节；总长度未知时 UI 用它显示进度，而不是一直停在 0%。 */
    val installDownloadedBytes: Long = 0L,
    val message: String? = null
)

/**
 * 首页 ViewModel。
 *
 * 首页只做「入口 + 概览」：
 *  · 最近查看 / 统计来自 Room 的 Flow，自动随数据变化；
 *  · 在线示例目录只是元数据（APK 内的 JSON），**不会在启动时下载任何模型**，
 *    只有用户点某一项时才下载那一个文件。
 */
class HomeViewModel(
    private val modelRepository: ModelRepository,
    private val showcaseRepository: ShowcaseRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                modelRepository.observeRecent(limit = 8),
                modelRepository.observeStats()
            ) { recent, stats ->
                recent to stats
            }.collect { (recent, stats) ->
                _uiState.update { it.copy(recent = recent, stats = stats) }
            }
        }
        // 在线示例区域已隐藏（见 [SHOWCASE_ENABLED]），不必再拉目录元数据，
        // 省掉一次启动时的网络请求。开关改回 true 时这里自动恢复。
        if (SHOWCASE_ENABLED) {
            loadCatalog()
        }
    }

    fun loadCatalog() {
        _uiState.update { it.copy(loadingCatalog = true, showcaseError = null) }
        viewModelScope.launch {
            showcaseRepository.catalog()
                .onSuccess { items ->
                    _uiState.update {
                        it.copy(showcase = items, loadingCatalog = false, showcaseError = null)
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            loadingCatalog = false,
                            showcaseError = error.message ?: "示例目录不可用"
                        )
                    }
                }
        }
    }

    /** 下载并入库一个在线示例（按需、单个）。 */
    fun installShowcase(item: ShowcaseItem) {
        if (_uiState.value.installingId != null) {
            return
        }
        _uiState.update {
            it.copy(
                installingId = item.id,
                installProgress = 0f,
                installDownloadedBytes = 0L,
                message = null
            )
        }
        viewModelScope.launch {
            val result = showcaseRepository.install(item) { downloaded, total ->
                _uiState.update { current ->
                    current.copy(
                        installProgress = if (total > 0) {
                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        },
                        installDownloadedBytes = downloaded
                    )
                }
            }
            _uiState.update {
                when (result) {
                    is ModelSaveResult.Success -> it.copy(
                        installingId = null,
                        installProgress = 0f,
                        installDownloadedBytes = 0L,
                        message = "已添加「${result.record.displayName}」"
                    )

                    is ModelSaveResult.Failure -> it.copy(
                        installingId = null,
                        installProgress = 0f,
                        installDownloadedBytes = 0L,
                        // 仓库层生成的已经是完整句子（含原因与地址），这里不再加前缀，
                        // 否则会出现「下载失败：下载失败：…」这种重复。
                        message = result.message
                    )
                }
            }
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    companion object {
        /**
         * 首页「在线示例」区域开关。
         *
         * 置为 false 时：不加载示例目录、不渲染列表，页面上不出现「下载并添加」入口。
         * 底层能力（[ShowcaseRepository] 及其下载器）保持不变，
         * 需要恢复功能时把这里改回 true 即可。
         */
        const val SHOWCASE_ENABLED = false

        fun factory(
            repository: ModelRepository,
            showcase: ShowcaseRepository
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(repository, showcase) }
        }
    }
}
