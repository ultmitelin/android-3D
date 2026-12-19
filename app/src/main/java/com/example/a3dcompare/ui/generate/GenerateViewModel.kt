package com.example.a3dcompare.ui.generate

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.model.ModelSaveResult
import com.example.a3dcompare.data.model.ModelSource
import com.example.a3dcompare.data.settings.SettingsRepository
import com.example.a3dcompare.network.Ai3dGenerationService
import com.example.a3dcompare.network.Ai3dServiceFactory
import com.example.a3dcompare.network.AiGenerationRequest
import com.example.a3dcompare.network.AiServiceException
import com.example.a3dcompare.network.AiTaskState
import com.example.a3dcompare.network.DownloadResult
import com.example.a3dcompare.network.ModelDownloader
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** AI 生成页面的状态机。 */
sealed interface GenerationUiState {
    data object Idle : GenerationUiState
    data object Submitting : GenerationUiState
    data class Running(val progress: Float?, val taskId: String, val statusText: String) : GenerationUiState
    data class Downloading(val progress: Float) : GenerationUiState
    data class Succeeded(val record: ModelRecord) : GenerationUiState
    data class Failed(
        val message: String,
        val needsConfiguration: Boolean = false,
        val retryable: Boolean = true
    ) : GenerationUiState
}

/** 已选中的待生成图片。字节已在 UI 层读入，ViewModel 不碰 ContentResolver。 */
data class SelectedImage(
    val bytes: ByteArray,
    val mime: String,
    val name: String
) {
    val sizeBytes: Int get() = bytes.size
}

data class GenerateUiState(
    val prompt: String = "",
    val generation: GenerationUiState = GenerationUiState.Idle,
    val aiConfigured: Boolean = false,
    val providerLabel: String = "未配置",
    val configurationHint: String? = null,
    /** 已选图片；null 表示走文本生成路径。 */
    val image: SelectedImage? = null,
    val imageTo3dAvailable: Boolean = false,
    val imageTo3dNotice: String =
        "选择一张 jpg / png / webp 图片即可生成 3D；上方文本描述可选，填了会一起送给上游作参考。",
    val history: List<ModelRecord> = emptyList()
)

/**
 * AI 生成 ViewModel。
 *
 * 设计要点：
 *  · 不伪造结果：未配置服务时直接进入「需要配置」状态，并给出可点击的配置入口；
 *  · 全流程可中断：离开页面 / 点取消会取消轮询协程，不会在后台空转；
 *  · 生成成功后必须经过「下载 -> 校验 -> 入库」三步，失败会明确报告；
 *  · 轮询有上限（MAX_POLLS），避免服务端一直返回 running 时无限请求。
 */
class GenerateViewModel(
    private val serviceFactory: Ai3dServiceFactory,
    private val downloader: ModelDownloader,
    private val modelRepository: ModelRepository,
    private val settingsRepository: SettingsRepository,
    private val cacheDir: File
) : ViewModel() {

    private val _uiState = MutableStateFlow(GenerateUiState())
    val uiState: StateFlow<GenerateUiState> = _uiState.asStateFlow()

    private var job: Job? = null

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                val service = serviceFactory.create()
                _uiState.update {
                    it.copy(
                        aiConfigured = settings.isAiConfigured,
                        // 图生 3D 与文本共用同一个代理端点，配置好即可用
                        imageTo3dAvailable = settings.isAiConfigured,
                        providerLabel = service.providerLabel,
                        configurationHint = if (settings.isAiConfigured) {
                            null
                        } else {
                            service.configurationHint()
                        }
                    )
                }
            }
        }
        viewModelScope.launch {
            modelRepository.observeModels(category = AI_CATEGORY).collect { models ->
                _uiState.update { it.copy(history = models) }
            }
        }
    }

    fun setPrompt(value: String) {
        _uiState.update { it.copy(prompt = value) }
    }

    /** 提交文本生成 3D 任务。 */
    fun submit() {
        val prompt = _uiState.value.prompt.trim()
        if (prompt.isEmpty()) {
            _uiState.update {
                it.copy(
                    generation = GenerationUiState.Failed(
                        message = "请先输入模型描述",
                        retryable = false
                    )
                )
            }
            return
        }

        val service = serviceFactory.create()
        if (!service.isConfigured) {
            _uiState.update {
                it.copy(
                    generation = GenerationUiState.Failed(
                        message = service.configurationHint(),
                        needsConfiguration = true,
                        retryable = false
                    )
                )
            }
            return
        }

        startGeneration(service, prompt)
    }

    // ---------------------------------------------------------------- 图片生成 3D

    /** 用户在系统图片选择器里选了一张图；字节已在 UI 层读好，避免 ViewModel 拿 Context。 */
    fun selectImage(bytes: ByteArray, mime: String, name: String) {
        _uiState.update {
            it.copy(
                image = SelectedImage(bytes = bytes, mime = mime, name = name),
                generation = GenerationUiState.Idle
            )
        }
    }

    fun clearImage() {
        _uiState.update { it.copy(image = null) }
    }

    /** 提交图片生成 3D。prompt 可选，填了就一起送给上游做参考。 */
    fun submitImage() {
        val image = _uiState.value.image
        if (image == null) {
            _uiState.update {
                it.copy(
                    generation = GenerationUiState.Failed(
                        message = "请先选择一张图片",
                        retryable = false
                    )
                )
            }
            return
        }

        val service = serviceFactory.create()
        if (!service.isConfigured) {
            _uiState.update {
                it.copy(
                    generation = GenerationUiState.Failed(
                        message = service.configurationHint(),
                        needsConfiguration = true,
                        retryable = false
                    )
                )
            }
            return
        }

        startGeneration(
            service = service,
            prompt = _uiState.value.prompt.trim(),
            request = AiGenerationRequest(
                prompt = _uiState.value.prompt.trim(),
                imageBytes = image.bytes,
                imageMime = image.mime,
                imageName = image.name
            )
        )
    }

    private fun startGeneration(
        service: Ai3dGenerationService,
        prompt: String,
        request: AiGenerationRequest = AiGenerationRequest(prompt = prompt)
    ) {
        job?.cancel()
        job = viewModelScope.launch {
            _uiState.update { it.copy(generation = GenerationUiState.Submitting) }

            val submitResult = if (request.imageBytes != null) {
                service.submitImage(request)
            } else {
                service.submit(request)
            }
            val ticket = submitResult.getOrNull()
            if (ticket == null) {
                val error = submitResult.exceptionOrNull() ?: IllegalStateException("提交任务失败")
                _uiState.update { it.copy(generation = error.toGenerationFailure()) }
                return@launch
            }

            _uiState.update {
                it.copy(
                    generation = GenerationUiState.Running(
                        progress = null,
                        taskId = ticket.taskId,
                        statusText = "任务已提交，等待服务端排队"
                    )
                )
            }

            var polls = 0
            while (polls < MAX_POLLS) {
                delay(POLL_INTERVAL_MS)
                polls++

                val pollResult = service.poll(ticket)
                val state = pollResult.getOrNull()
                if (state == null) {
                    val error = pollResult.exceptionOrNull() ?: IllegalStateException("查询任务失败")
                    _uiState.update { it.copy(generation = error.toGenerationFailure()) }
                    return@launch
                }

                when (state) {
                    is AiTaskState.Queued -> _uiState.update {
                        it.copy(
                            generation = GenerationUiState.Running(
                                progress = null,
                                taskId = ticket.taskId,
                                statusText = "排队中…"
                            )
                        )
                    }

                    is AiTaskState.Running -> _uiState.update {
                        it.copy(
                            generation = GenerationUiState.Running(
                                progress = state.progress,
                                taskId = ticket.taskId,
                                statusText = "生成中…"
                            )
                        )
                    }

                    is AiTaskState.Failed -> {
                        _uiState.update {
                            it.copy(
                                generation = GenerationUiState.Failed(
                                    message = state.message,
                                    retryable = true
                                )
                            )
                        }
                        return@launch
                    }

                    is AiTaskState.Succeeded -> {
                        downloadAndSave(state.modelUrl, state.suggestedName, prompt)
                        return@launch
                    }
                }
            }

            _uiState.update {
                it.copy(
                    generation = GenerationUiState.Failed(
                        message = "轮询超时（已等待约 ${MAX_POLLS * POLL_INTERVAL_MS / 1000} 秒），" +
                            "任务可能仍在服务端运行，稍后可在服务端查看结果",
                        retryable = true
                    )
                )
            }
        }
    }

    private suspend fun downloadAndSave(modelUrl: String, suggestedName: String?, prompt: String) {
        _uiState.update { it.copy(generation = GenerationUiState.Downloading(0f)) }

        val download = downloader.downloadModel(
            url = modelUrl,
            targetDir = cacheDir,
            baseName = "ai-${System.currentTimeMillis()}"
        ) { downloaded, total ->
            if (total > 0) {
                _uiState.update {
                    it.copy(
                        generation = GenerationUiState.Downloading(
                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        )
                    )
                }
            }
        }

        when (download) {
            is DownloadResult.Failure -> _uiState.update {
                it.copy(
                    generation = GenerationUiState.Failed(
                        message = buildString {
                            append("模型下载失败：")
                            append(download.message)
                            download.hint?.let { append("\n").append(it) }
                        },
                        retryable = true
                    )
                )
            }

            is DownloadResult.Success -> {
                val name = suggestedName?.takeIf { it.isNotBlank() }
                    ?: download.suggestedName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                    ?: "AI 生成 ${System.currentTimeMillis()}"
                val result = modelRepository.saveDownloadedFile(
                    file = download.file,
                    displayName = name,
                    source = ModelSource.AI,
                    originUrl = download.finalUrl.ifBlank { modelUrl },
                    note = if (prompt.isBlank()) "图片生成 3D" else "提示词：$prompt",
                    category = AI_CATEGORY
                )
                _uiState.update {
                    when (result) {
                        is ModelSaveResult.Success -> it.copy(
                            generation = GenerationUiState.Succeeded(result.record),
                            prompt = "",
                            image = null
                        )

                        is ModelSaveResult.Failure -> it.copy(
                            generation = GenerationUiState.Failed(
                                message = result.message,
                                retryable = true
                            )
                        )
                    }
                }
            }
        }
    }

    /** 取消轮询 / 重置状态。 */
    fun cancel() {
        job?.cancel()
        job = null
        _uiState.update { it.copy(generation = GenerationUiState.Idle) }
    }

    fun reset() {
        job?.cancel()
        job = null
        _uiState.update { it.copy(generation = GenerationUiState.Idle) }
    }

    private fun Throwable.toGenerationFailure(): GenerationUiState.Failed {
        val needsConfig = this is AiServiceException.ConfigurationRequired
        return GenerationUiState.Failed(
            message = message ?: "未知错误",
            needsConfiguration = needsConfig,
            retryable = !needsConfig && this !is AiServiceException.Unsupported
        )
    }

    companion object {
        const val AI_CATEGORY = "AI 生成"
        private const val POLL_INTERVAL_MS = 2_000L
        private const val MAX_POLLS = 300

        fun factory(
            serviceFactory: Ai3dServiceFactory,
            downloader: ModelDownloader,
            repository: ModelRepository,
            settings: SettingsRepository,
            cacheDir: File
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                GenerateViewModel(serviceFactory, downloader, repository, settings, cacheDir)
            }
        }
    }
}
