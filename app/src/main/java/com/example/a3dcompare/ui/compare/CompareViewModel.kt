package com.example.a3dcompare.ui.compare

import com.example.a3dcompare.data.commerce.CommerceRepository
import com.example.a3dcompare.data.commerce.ProductDetail
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.model.ModelRepository
import com.example.a3dcompare.data.model.ModelStats
import com.example.a3dcompare.data.settings.AppSettings
import com.example.a3dcompare.data.settings.SettingsRepository
import com.example.a3dcompare.webengine.bridge.CompareSlot
import com.example.a3dcompare.webengine.bridge.EngineCommand
import com.example.a3dcompare.webengine.bridge.EngineEvent
import com.example.a3dcompare.webengine.bridge.ViewMode
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 单个槽位的加载状态。 */
sealed interface SlotUiState {
    data object Empty : SlotUiState
    data class Loading(val progress: Float) : SlotUiState
    data class Loaded(val durationMs: Long) : SlotUiState
    data class Error(val code: String, val message: String) : SlotUiState
}

data class CompareUiState(
    val modelA: ModelRecord? = null,
    val modelB: ModelRecord? = null,
    val slotA: SlotUiState = SlotUiState.Empty,
    val slotB: SlotUiState = SlotUiState.Empty,
    /** 两个槽位的模型参数；null = 尚未统计完（或分析失败），UI 显示「分析中/暂不可用」。 */
    val statsA: ModelStats? = null,
    val statsB: ModelStats? = null,
    /** A 槽位的商品上下文；与模型状态相互独立，商品没有模型时仍然存在。 */
    val productA: CompareProductContext? = null,
    /** B 槽位的商品上下文。 */
    val productB: CompareProductContext? = null,
    val mode: ViewMode = ViewMode.TEXTURE,
    val syncEnabled: Boolean = true,
    val fullscreen: Boolean = false,
    /** 全屏态下聚焦的单个槽位；null 表示左右双槽位。退出全屏时自动清空。 */
    val fullscreenSlot: CompareSlot? = null,
    val engineReady: Boolean = false,
    val engineMessage: String? = null,
    /** 商品侧的一次性提示（商品被删除等），与引擎错误分开，避免混在同一个横幅里。 */
    val productNotice: String? = null,
    val library: List<ModelRecord> = emptyList(),
) {
    fun slotState(slot: CompareSlot): SlotUiState =
        if (slot == CompareSlot.A) slotA else slotB

    fun modelOf(slot: CompareSlot): ModelRecord? =
        if (slot == CompareSlot.A) modelA else modelB

    fun productOf(slot: CompareSlot): CompareProductContext? =
        if (slot == CompareSlot.A) productA else productB

    /** 是否处于「商品比较」模式（任一槽位有商品）。 */
    val hasProducts: Boolean get() = (productA != null) || (productB != null)
}

/**
 * 对比页 ViewModel。
 *
 * 与 WebView 的耦合方式：
 *  · 向下：通过 [commands] 流把 [EngineCommand] 交给 Compose 层，再由 WebEngineHolder 下发；
 *  · 向上：Compose 层把 [EngineEvent] 交回 [onEngineEvent]；
 *  这样 ViewModel 不持有任何 WebView 引用，既避免了内存泄漏，也让状态流转可单元测试。
 */
class CompareViewModel(
    private val modelRepository: ModelRepository,
    private val commerceRepository: CommerceRepository,
    // 只在初始化时读一次（默认视图模式 / 默认同步开关），不需要长期持有
    settings: AppSettings = AppSettings()
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        CompareUiState(
            mode = ViewMode.fromStored(settings.defaultViewMode),
            syncEnabled = settings.syncByDefault
        )
    )
    val uiState: StateFlow<CompareUiState> = _uiState.asStateFlow()

    private val _commands = MutableSharedFlow<EngineCommand>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val commands: SharedFlow<EngineCommand> = _commands.asSharedFlow()

    /** 每个槽位当前的商品载入会话；用对象身份判断异步结果是否已过期。 */
    private val sessions = mutableMapOf<CompareSlot, ProductSession>()

    init {
        viewModelScope.launch {
            modelRepository.observeModels().collect { models ->
                _uiState.update { it.copy(library = models) }
            }
        }
    }

    /** 选择模型并下发加载指令。 */
    fun selectModel(slot: CompareSlot, record: ModelRecord) {
        _uiState.update { state ->
            // 换模型后立即清掉旧参数，避免在新模型加载期间继续展示上一个模型的数字
            if (slot == CompareSlot.A) {
                state.copy(modelA = record, slotA = SlotUiState.Loading(0f), statsA = null)
            } else {
                state.copy(modelB = record, slotB = SlotUiState.Loading(0f), statsB = null)
            }
        }

        emit(loadCommand(slot, record))

        viewModelScope.launch {
            modelRepository.markOpened(record.id)
        }
    }

    /** 重试当前槽位（例如渲染进程重建后）。 */
    fun retry(slot: CompareSlot) {
        val record = _uiState.value.modelOf(slot) ?: return
        selectModel(slot, record)
    }

    /* --------------------------- 商品上下文 --------------------------- */

    /**
     * 把商品载入指定槽位。
     *
     * 只影响 [slot]：另一个槽位的商品、模型与加载状态完全不动，因此 A 槽位换 SKU
     * 或换商品都不会波及 B。
     *
     * 内部订阅 `observeProductDetail`，商品被删除 / SKU 被删除 / 解除模型关联时
     * 会自动重算，UI 不会残留失效引用。
     */
    fun loadProductIntoSlot(productId: String, slot: CompareSlot) {
        closeSession(slot)
        val session = ProductSession(productId = productId, slot = slot)
        sessions[slot] = session
        setProduct(slot, CompareProductContext.loading(productId))
        session.job = viewModelScope.launch {
            commerceRepository.observeProductDetail(productId).collect { detail ->
                // 槽位已换商品 / 已清空：旧结果一律丢弃，防止快速切换时状态错位
                if (session.closed || sessions[slot] !== session) return@collect
                session.detail = detail
                if (detail == null) {
                    onProductGone(session)
                } else {
                    applyDetail(session, detail)
                }
            }
        }
    }

    /** 清空槽位：商品上下文与模型选择一起移除（商品本身与模型库都不受影响）。 */
    fun clearProductFromSlot(slot: CompareSlot) {
        closeSession(slot)
        setProduct(slot, null)
        setModel(slot, null)
    }

    fun clearSlot(slot: CompareSlot) {
        clearProductFromSlot(slot)
    }

    /**
     * 切换槽位的 SKU。
     *
     * @param variantId null 表示「商品默认（不区分规格）」
     * 过期调用（[productId] 与当前槽位不符）直接忽略，保证旧界面的回调写不进新状态。
     */
    fun selectProductVariant(productId: String, variantId: String?, slot: CompareSlot) {
        val session = sessions[slot] ?: return
        if (session.productId != productId) return
        val detail = session.detail ?: return
        if (variantId != null && detail.variants.none { it.id == variantId }) return
        if (session.variantId == variantId) return
        session.variantId = variantId
        // 换 SKU 后，之前的手动模型选择不再适用
        session.manualModelId = null
        applyDetail(session, detail)
    }

    /** 商品关联了多个模型且没有主模型时，由用户指定用哪一个。 */
    fun chooseProductModel(modelId: String, slot: CompareSlot) {
        val session = sessions[slot] ?: return
        val detail = session.detail ?: return
        if (detail.models.none { it.id == modelId }) return
        session.manualModelId = modelId
        applyDetail(session, detail)
    }

    fun dismissProductNotice() {
        _uiState.update { it.copy(productNotice = null) }
    }

    /** 按当前商品详情 + SKU 选择重算商品上下文与模型，并同步到引擎。 */
    private fun applyDetail(session: ProductSession, detail: ProductDetail) {
        // SKU 被删除后自动回落到商品级，避免继续展示已失效的规格
        val variantId = session.variantId?.takeIf { id -> detail.variants.any { it.id == id } }
        session.variantId = variantId

        val resolution = ProductModelResolver.resolve(detail, variantId, session.manualModelId)
        setProduct(session.slot, detail.toCompareContext(variantId, resolution))

        val record = (resolution as? ProductModelResolution.Resolved)
            ?.let { resolved -> detail.models.firstOrNull { it.id == resolved.modelId } }
        setModel(session.slot, record)
    }

    private fun onProductGone(session: ProductSession) {
        closeSession(session.slot)
        setProduct(session.slot, CompareProductContext.missing(session.productId))
        setModel(session.slot, null)
        _uiState.update {
            it.copy(productNotice = "槽位 ${session.slot.wire} 的商品已被删除，已清理该槽位的商品信息")
        }
    }

    private fun closeSession(slot: CompareSlot) {
        sessions.remove(slot)?.let { session ->
            session.closed = true
            session.job?.cancel()
            session.job = null
        }
    }

    private fun setProduct(slot: CompareSlot, context: CompareProductContext?) {
        _uiState.update { state ->
            if (slot == CompareSlot.A) state.copy(productA = context) else state.copy(productB = context)
        }
    }

    /**
     * 让槽位的模型跟随商品解析结果。
     *
     * 模型没变时什么都不做：既不下发重复的加载指令，也不会把已统计好的参数清掉。
     * 模型从「有」变「无」时只清模型，保留商品上下文（无模型商品依然能比较）。
     */
    private fun setModel(slot: CompareSlot, record: ModelRecord?) {
        val current = _uiState.value.modelOf(slot)
        if (current?.id == record?.id) return
        if (record == null) {
            // 走到这里 current 必然非空（两边都为 null 已经在上面 return）
            clearModelOnly(slot)
        } else {
            selectModel(slot, record)
        }
    }

    private fun clearModelOnly(slot: CompareSlot) {
        _uiState.update { state ->
            if (slot == CompareSlot.A) {
                state.copy(modelA = null, slotA = SlotUiState.Empty, statsA = null)
            } else {
                state.copy(modelB = null, slotB = SlotUiState.Empty, statsB = null)
            }
        }
        emit(EngineCommand.ClearSlot(slot))
    }

    /** 单个槽位的商品载入会话。 */
    private class ProductSession(val productId: String, val slot: CompareSlot) {
        var job: Job? = null
        var detail: ProductDetail? = null
        var variantId: String? = null
        var manualModelId: String? = null
        var closed: Boolean = false
    }

    fun setMode(mode: ViewMode) {
        if (_uiState.value.mode == mode) {
            return
        }
        _uiState.update { it.copy(mode = mode) }
        emit(EngineCommand.SetViewMode(mode))
    }

    fun setSyncEnabled(enabled: Boolean) {
        if (_uiState.value.syncEnabled == enabled) {
            return
        }
        _uiState.update { it.copy(syncEnabled = enabled) }
        emit(EngineCommand.SetSyncEnabled(enabled))
    }

    fun resetCamera() {
        emit(EngineCommand.ResetCamera(null))
    }

    fun setFullscreen(fullscreen: Boolean) {
        val current = _uiState.value
        if (current.fullscreen == fullscreen) return
        _uiState.update {
            it.copy(
                fullscreen = fullscreen,
                // 退出全屏时一并恢复双槽位，下次进入全屏重新开始
                fullscreenSlot = if (fullscreen) it.fullscreenSlot else null
            )
        }
        if (!fullscreen && current.fullscreenSlot != null) {
            emit(EngineCommand.SetFocusSlot(null))
        }
    }

    /**
     * 切换单模型全屏：再次点击当前聚焦槽位（或传入 null）恢复左右双槽位。
     * 仅在全屏态且该槽位有模型时生效。
     */
    fun toggleFullscreenSlot(slot: CompareSlot) {
        val current = _uiState.value
        if (!current.fullscreen) return
        val next = if (current.fullscreenSlot == slot) {
            // 再次点击当前聚焦槽位（或从返回键兜底恢复）：无条件恢复双槽位
            null
        } else {
            // 该槽位没有模型时不允许进入单模型全屏
            if (current.modelOf(slot) == null) return
            slot
        }
        _uiState.update { it.copy(fullscreenSlot = next) }
        emit(EngineCommand.SetFocusSlot(next))
    }

    /** 页面首次进入 / WebView 重建后，把当前选择重新推给引擎。 */
    fun resendSelections() {
        val state = _uiState.value
        state.modelA?.let { record -> emit(loadCommand(CompareSlot.A, record)) }
        state.modelB?.let { record -> emit(loadCommand(CompareSlot.B, record)) }
        emit(EngineCommand.SetViewMode(state.mode))
        emit(EngineCommand.SetSyncEnabled(state.syncEnabled))
        emit(EngineCommand.SetFocusSlot(state.fullscreenSlot))
    }

    /**
     * 组装加载指令。
     *
     * [ModelRecord.orientation] 已在仓库层被 `ModelOrientation.sanitize` 归一化，
     * 这里再经引擎协议下发，保证「原网页 PRESET 里的朝向修正」在 App 内一样生效。
     */
    private fun loadCommand(slot: CompareSlot, record: ModelRecord): EngineCommand.LoadModel =
        EngineCommand.LoadModel(
            slot = slot,
            modelId = record.id,
            url = modelRepository.modelUrl(record),
            orientation = record.orientation
        )

    /** 处理来自网页的事件。 */
    fun onEngineEvent(event: EngineEvent) {
        when (event) {
            is EngineEvent.Ready -> _uiState.update {
                it.copy(engineReady = true, engineMessage = null)
            }

            is EngineEvent.ModelLoading -> updateSlot(event.slot) { SlotUiState.Loading(0f) }

            is EngineEvent.ModelProgress -> updateSlot(event.slot) { current ->
                if (current is SlotUiState.Loading) {
                    SlotUiState.Loading(event.progress)
                } else {
                    current
                }
            }

            is EngineEvent.ModelLoaded -> updateSlot(event.slot) {
                SlotUiState.Loaded(event.durationMs)
            }

            is EngineEvent.ModelStats -> applyModelStats(event)

            is EngineEvent.ModelError -> updateSlot(event.slot) {
                SlotUiState.Error(event.code, event.message)
            }

            is EngineEvent.ViewModeChanged -> {
                if (!event.ok) {
                    _uiState.update {
                        it.copy(
                            engineMessage = when (event.reason) {
                                "NO_MODEL" -> "先选择模型后再切换视图模式"
                                else -> "切换视图失败：${event.reason ?: "未知原因"}"
                            }
                        )
                    }
                }
            }

            is EngineEvent.SlotCleared -> Unit

            is EngineEvent.ProtocolError -> _uiState.update {
                it.copy(engineMessage = "引擎通信异常（${event.code}）：${event.message}")
            }

            is EngineEvent.CameraChanged -> Unit

            is EngineEvent.UserAction -> Unit

            is EngineEvent.Disposed -> _uiState.update { it.copy(engineReady = false) }

            is EngineEvent.Unknown -> Unit
        }
    }

    /**
     * 接收参数统计结果。
     *
     * 文件大小优先取模型库里的精确字节数：模型资源走 appassets 自定义协议，
     * WebView 的 Resource Timing 常常拿不到 encodedBodySize，JS 侧多为 null。
     */
    private fun applyModelStats(event: EngineEvent.ModelStats) {
        val slot = event.slot ?: return
        val record = _uiState.value.modelOf(slot) ?: return
        // 迟到的结果（模型已换 / 已清空）直接丢弃，避免参数张冠李戴
        if ((event.modelId != null) && (event.modelId != record.id)) {
            return
        }

        val filled = event.stats.copy(
            fileSizeBytes = event.stats.fileSizeBytes ?: record.sizeBytes
        )
        _uiState.update { state ->
            if (slot == CompareSlot.A) state.copy(statsA = filled) else state.copy(statsB = filled)
        }
    }

    fun dismissEngineMessage() {
        _uiState.update { it.copy(engineMessage = null) }
    }

    /** 记录用户切到别的 Tab 再回来时不重复提示。 */
    fun markEngineReady() {
        _uiState.update { it.copy(engineReady = true) }
    }

    private fun updateSlot(slot: CompareSlot?, transform: (SlotUiState) -> SlotUiState) {
        if (slot == null) {
            return
        }
        _uiState.update { state ->
            if (slot == CompareSlot.A) {
                state.copy(slotA = transform(state.slotA))
            } else {
                state.copy(slotB = transform(state.slotB))
            }
        }
    }

    private fun emit(command: EngineCommand) {
        _commands.tryEmit(command)
    }

    companion object {
        fun factory(
            repository: ModelRepository,
            commerce: CommerceRepository,
            settings: SettingsRepository
        ): ViewModelProvider.Factory = viewModelFactory {
            // 设置只在初始化时读一次（默认视图模式 / 默认同步开关）
            initializer { CompareViewModel(repository, commerce, settings.current()) }
        }
    }
}
