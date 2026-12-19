package com.example.a3dcompare.ui.compare

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.core.findActivity
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.ui.components.CompareGlyph
import com.example.a3dcompare.ui.components.MessageBanner
import com.example.a3dcompare.ui.components.SourceBadge
import com.example.a3dcompare.ui.navigation.CompareLaunch
import com.example.a3dcompare.webengine.CompareWebView
import com.example.a3dcompare.webengine.WebAssetConfig
import com.example.a3dcompare.webengine.WebFileChooserDelegate
import com.example.a3dcompare.webengine.bridge.CompareSlot
import com.example.a3dcompare.webengine.bridge.ViewMode
import com.example.a3dcompare.webengine.bridge.WebEngineHolder

/**
 * 3D 视口在普通态占屏幕可用高度的比例。
 *
 * 视口刻意收窄：参数对比现在是图片区下方的**一长页**（滚动看全部），
 * 需要比原先「固定 84dp 小框」多得多的纵向空间；
 * 同时用 [VIEWPORT_MIN_HEIGHT] / [VIEWPORT_MAX_HEIGHT] 兜底，保证模型仍然看得清。
 */
private const val VIEWPORT_HEIGHT_RATIO = 0.40f

private val VIEWPORT_MIN_HEIGHT = 200.dp
private val VIEWPORT_MAX_HEIGHT = 340.dp

/** 收窄后的视图模式按钮高度（M3 Button 默认 40dp，占位更高）。 */
private val CONTROL_BUTTON_HEIGHT = 34.dp

/**
 * 退出全屏时还原屏幕方向。
 *
 * 进入全屏前通常为 [ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED]，直接还原它会继续跟随
 * 传感器：如果退出时手机仍横着拿，界面就会停在横屏。
 * 本应用常规界面是竖屏布局，因此原方向为 UNSPECIFIED 时显式切回竖屏。
 */
private fun restorePortraitOrientation(activity: Activity, previous: Int?) {
    activity.requestedOrientation = when (previous) {
        null, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED ->
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

        else -> previous
    }
}

/**
 * 对比页：原生 UI 负责选择、状态与模式切换，WebView 只负责渲染。
 *
 * 资源生命周期：
 *  · 切换 Tab 离开页面 -> WebView 被销毁，网页收到 dispose 指令（释放 WebGL 资源）；
 *  · 重新进入 -> 新的 WebView 加载页面，页面就绪后自动重放当前模型选择；
 *  · 渲染进程崩溃 -> crashToken 自增，重建 WebView，同样自动重放选择。
 */
@Composable
fun CompareScreen(
    container: AppContainer,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    onFullscreenChanged: (Boolean) -> Unit = {},
    /** 来自商品库的「比较这两个商品」请求；为 null 表示本次进入不是由商品库发起。 */
    pendingCompare: CompareLaunch? = null,
    /** 请求被消费后回调，保证同一个请求不会被重复载入。 */
    onPendingCompareConsumed: () -> Unit = {},
    /** 去商品库重新挑选商品。 */
    onOpenProducts: () -> Unit = {}
) {
    val viewModel: CompareViewModel = viewModel(
        factory = CompareViewModel.factory(
            repository = container.modelRepository,
            commerce = container.commerceRepository,
            settings = container.settingsRepository
        )
    )
    val state by viewModel.uiState.collectAsState()

    val engine = remember { WebEngineHolder(WebAssetConfig.APP_PAGE_PREFIX) }
    var crashToken by remember { mutableIntStateOf(0) }
    var pickerSlot by remember { mutableStateOf<CompareSlot?>(null) }

    // 引擎事件 -> ViewModel
    DisposableEffect(engine, viewModel) {
        engine.onEvent = { event -> viewModel.onEngineEvent(event) }
        onDispose { engine.onEvent = null }
    }

    // ViewModel 指令 -> 引擎（页面未就绪时由 holder 排队）
    LaunchedEffect(engine, viewModel) {
        viewModel.commands.collect { command -> engine.send(command) }
    }

    // 商品库发起的比较请求：只消费一次，避免反复载入覆盖用户后续的手动调整。
    // 放在指令收集器之后声明，确保载入产生的 LoadModel 能有人接。
    LaunchedEffect(pendingCompare, viewModel) {
        val request = pendingCompare ?: return@LaunchedEffect
        viewModel.loadProductIntoSlot(request.productAId, CompareSlot.A)
        viewModel.loadProductIntoSlot(request.productBId, CompareSlot.B)
        onPendingCompareConsumed()
    }

    // <input type=file> 支持（当前引擎页没有上传控件，保留能力以备扩展）
    val chooserHolder = remember { mutableStateOf<WebFileChooserDelegate?>(null) }
    val documentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        chooserHolder.value?.onResult(uris)
    }
    val chooserDelegate = remember {
        WebFileChooserDelegate { mimeTypes -> documentLauncher.launch(mimeTypes) }
            .also { chooserHolder.value = it }
    }

    // 全屏：隐藏系统栏 + 切到横屏（左右两个槽位各占半个横屏宽度），退出页面时恢复
    val view = LocalView.current
    val activity = LocalContext.current.findActivity()
    // 进入全屏前宿主 Activity 的原始方向，用于退出全屏时还原
    var orientationBeforeFullscreen by remember {
        mutableStateOf<Int?>(null)
    }

    // 全屏下返回键先退出全屏，而不是直接退出应用 / 切回上一个 Tab。
    // 注意：必须声明在这里（早于 WebView 内部的 BackHandler），
    // 但 Compose 的 BackHandler 是后注册优先生效——引擎页是单页应用，
    // canGoBack 恒为 false，因此不会抢走这个手势。
    BackHandler(enabled = state.fullscreen) {
        val focused = state.fullscreenSlot
        if (focused != null) {
            // 单模型全屏下返回键先回到左右双槽位全屏
            viewModel.toggleFullscreenSlot(focused)
        } else {
            viewModel.setFullscreen(false)
        }
    }

    LaunchedEffect(state.fullscreen) {
        onFullscreenChanged(state.fullscreen)
        val host = activity ?: return@LaunchedEffect
        val window = host.window
        val controller = WindowCompat.getInsetsController(window, view)
        if (state.fullscreen) {
            // 首次进入全屏时记录原始方向；SENSOR_LANDSCAPE 允许左右两个横屏方向跟随传感器
            if (orientationBeforeFullscreen == null) {
                orientationBeforeFullscreen = host.requestedOrientation
            }
            host.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            restorePortraitOrientation(host, orientationBeforeFullscreen)
            orientationBeforeFullscreen = null
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            onFullscreenChanged(false)
            activity?.let { host ->
                restorePortraitOrientation(host, orientationBeforeFullscreen)
                orientationBeforeFullscreen = null
                WindowCompat.getInsetsController(host.window, view)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 图片区高度：普通态按屏幕高度收窄成一个固定值，剩下的空间整体让给下方参数长页。
    val viewportHeight = (LocalConfiguration.current.screenHeightDp.dp * VIEWPORT_HEIGHT_RATIO)
        .coerceIn(VIEWPORT_MIN_HEIGHT, VIEWPORT_MAX_HEIGHT)

    Column(modifier = modifier.fillMaxSize()) {
        if (!state.fullscreen) {
            CompareHeader(
                state = state,
                onPickSlot = { pickerSlot = it },
                onClearSlot = viewModel::clearSlot,
                onOpenLibrary = onOpenLibrary,
                onOpenProducts = onOpenProducts
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (state.fullscreen) {
                        Modifier
                            .weight(1f)
                            // 横屏全屏时避开刘海/挖孔，避免模型与关闭按钮被遮挡
                            .windowInsetsPadding(WindowInsets.displayCutout)
                    } else {
                        Modifier.height(viewportHeight)
                    }
                )
                .background(MaterialTheme.colorScheme.surface)
        ) {
            CompareWebView(
                engine = engine,
                crashToken = crashToken,
                fileChooserDelegate = chooserDelegate,
                onRenderProcessGone = { crashToken++ },
                onPageReady = { viewModel.resendSelections() }
            )

            // 每个槽位的状态覆盖层：单模型全屏时只保留聚焦槽位的面板
            if (state.fullscreenSlot == null || state.fullscreenSlot == CompareSlot.A) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    SlotStatusPanel(
                        label = "A",
                        record = state.modelA,
                        product = state.productA,
                        slotState = state.slotA,
                        onRetry = { viewModel.retry(CompareSlot.A) }
                    )
                }
            }
            if (state.fullscreenSlot == null || state.fullscreenSlot == CompareSlot.B) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    SlotStatusPanel(
                        label = "B",
                        record = state.modelB,
                        product = state.productB,
                        slotState = state.slotB,
                        onRetry = { viewModel.retry(CompareSlot.B) }
                    )
                }
            }

            if (!state.engineReady) {
                Text(
                    text = "3D 引擎初始化中…",
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (state.fullscreen) {
                val focusedSlot = state.fullscreenSlot
                if (focusedSlot == null) {
                    // 左右双槽位全屏：每个模型右下角各一个方形按钮，点击进入单模型全屏
                    Row(modifier = Modifier.fillMaxSize()) {
                        CompareSlot.entries.forEach { slot ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.BottomEnd
                            ) {
                                if (state.modelOf(slot) != null) {
                                    SingleSlotFullscreenButton(
                                        expanded = false,
                                        contentDescription = "槽位 ${slot.wire} 单模型全屏",
                                        onClick = { viewModel.toggleFullscreenSlot(slot) },
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // 单模型全屏：按钮固定在右下角，点击恢复左右双槽位
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.BottomEnd
                    ) {
                        if (state.modelOf(focusedSlot) != null) {
                            SingleSlotFullscreenButton(
                                expanded = true,
                                contentDescription = "退出单模型全屏",
                                onClick = { viewModel.toggleFullscreenSlot(focusedSlot) },
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                // 退出全屏按钮移到左下角，避免与 B 槽位 / 聚焦模型右下角的按钮重叠
                IconButton(
                    onClick = { viewModel.setFullscreen(false) },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
                            RoundedCornerShape(50)
                        )
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "退出全屏")
                }
            }
        }

        // 工具条 + 参数对比：共用**同一个滚动区域**（图片区下方的一长页）。
        // 工具条放在滚动区最前面，向上翻页时会跟着一起滚出去，
        // 把屏幕全给参数内容，不再常驻占高。
        if (!state.fullscreen) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                CompareControls(
                    mode = state.mode,
                    syncEnabled = state.syncEnabled,
                    onModeChange = viewModel::setMode,
                    onSyncChange = viewModel::setSyncEnabled,
                    onReset = viewModel::resetCamera,
                    onFullscreen = { viewModel.setFullscreen(true) }
                )

                if (state.hasProducts) {
                    ProductComparePanel(
                        state = state,
                        onSelectVariant = { slot, productId, variantId ->
                            viewModel.selectProductVariant(productId, variantId, slot)
                        },
                        onChooseModel = { slot, modelId ->
                            viewModel.chooseProductModel(modelId, slot)
                        }
                    )
                }
                // 表格不再内部滚动，统一交给外层长页，避免嵌套抢手势
                ModelStatsPanel(state = state, statsTableMaxHeight = null)
            }
        }

        if (state.productNotice != null && !state.fullscreen) {
            MessageBanner(
                message = state.productNotice!!,
                onDismiss = viewModel::dismissProductNotice
            )
        }

        if (state.engineMessage != null && !state.fullscreen) {
            MessageBanner(
                message = state.engineMessage!!,
                onDismiss = viewModel::dismissEngineMessage,
                isError = true
            )
        }
    }

    pickerSlot?.let { slot ->
        ModelPickerDialog(
            slot = slot,
            models = state.library,
            onDismiss = { pickerSlot = null },
            onPick = { record ->
                viewModel.selectModel(slot, record)
                pickerSlot = null
            },
            onOpenLibrary = {
                pickerSlot = null
                onOpenLibrary()
            }
        )
    }
}

/**
 * 全屏态下的单模型全屏切换按钮：方形（轻微圆角），悬浮在槽位/模型右下角。
 *
 * [expanded] 为 true 时表示当前已处于单模型全屏，图标改为向内收缩，点击恢复左右双槽位。
 */
@Composable
private fun SingleSlotFullscreenButton(
    expanded: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                shape = shape
            )
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center
    ) {
        FullscreenSlotGlyph(
            expanded = expanded,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * 单模型全屏图标：四角括号。
 * 不依赖 material-icons-extended 扩展图标库，与 [CompareGlyph] 一样使用 Canvas 绘制。
 */
@Composable
private fun FullscreenSlotGlyph(
    expanded: Boolean,
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.11f
        val outer = 0.08f
        val inner = 0.42f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(
                color = color,
                start = Offset(x1 * size.width, y1 * size.height),
                end = Offset(x2 * size.width, y2 * size.height),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
        if (expanded) {
            // 已单模型全屏：顶点在内侧，四条短边朝外（收缩）
            line(outer, inner, inner, inner)
            line(inner, outer, inner, inner)
            line(1f - inner, inner, 1f - outer, inner)
            line(1f - inner, outer, 1f - inner, inner)
            line(outer, 1f - inner, inner, 1f - inner)
            line(inner, 1f - inner, inner, 1f - outer)
            line(1f - inner, 1f - inner, 1f - outer, 1f - inner)
            line(1f - inner, 1f - inner, 1f - inner, 1f - outer)
        } else {
            // 双槽位全屏：顶点在外侧，四条短边朝内（放大到单模型全屏）
            line(outer, outer, inner, outer)
            line(outer, outer, outer, inner)
            line(1f - outer, outer, 1f - inner, outer)
            line(1f - outer, outer, 1f - outer, inner)
            line(outer, 1f - outer, inner, 1f - outer)
            line(outer, 1f - outer, outer, 1f - inner)
            line(1f - outer, 1f - outer, 1f - inner, 1f - outer)
            line(1f - outer, 1f - outer, 1f - outer, 1f - inner)
        }
    }
}

@Composable
private fun CompareHeader(
    state: CompareUiState,
    onPickSlot: (CompareSlot) -> Unit,
    onClearSlot: (CompareSlot) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenProducts: () -> Unit
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CompareGlyph(color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (state.hasProducts) "商品对比" else "模型对比",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onOpenLibrary) { Text("模型库") }
            TextButton(onClick = onOpenProducts) { Text("商品库") }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SlotSelector(
                slot = "A",
                record = state.modelA,
                product = state.productA,
                modifier = Modifier.weight(1f),
                onPick = { onPickSlot(CompareSlot.A) },
                onClear = { onClearSlot(CompareSlot.A) }
            )
            SlotSelector(
                slot = "B",
                record = state.modelB,
                product = state.productB,
                modifier = Modifier.weight(1f),
                onPick = { onPickSlot(CompareSlot.B) },
                onClear = { onClearSlot(CompareSlot.B) }
            )
        }
    }
}

@Composable
private fun SlotSelector(
    slot: String,
    record: ModelRecord?,
    product: CompareProductContext?,
    modifier: Modifier = Modifier,
    onPick: () -> Unit,
    onClear: () -> Unit
) {
    // 有商品时优先显示商品名，副标题降级为模型名（或「无模型」）
    val title = product?.titleOrPlaceholder ?: record?.displayName ?: "点击选择模型"
    val subtitle = when {
        product == null -> null
        record != null -> record.displayName
        product.requiresModelChoice -> "待选择模型"
        product.missing -> "商品已删除"
        else -> "无 3D 模型"
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        )
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onPick)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "槽位 $slot",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (record == null && product == null) {
                        FontWeight.Normal
                    } else {
                        FontWeight.Medium
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (record != null || product != null) {
                IconButton(onClick = onClear) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "清空槽位",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
            }
        }
    }
}

@Composable
private fun SlotStatusPanel(
    label: String,
    record: ModelRecord?,
    product: CompareProductContext?,
    slotState: SlotUiState,
    onRetry: () -> Unit
) {
    val background = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)
    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = background)
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = "$label · ${record?.displayName ?: product?.titleOrPlaceholder ?: "未选择"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            when (slotState) {
                SlotUiState.Empty -> Text(
                    // 有商品但没模型时，不能写成「等待选择」——模型本来就不存在
                    text = when {
                        product?.missing == true -> "商品已删除"
                        product != null -> "无 3D 模型 · 仅比较商品信息"
                        else -> "等待选择"
                    },
                    style = MaterialTheme.typography.labelSmall
                )

                is SlotUiState.Loading -> {
                    Text(
                        text = "加载中 ${(slotState.progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall
                    )
                    LinearProgressIndicator(
                        progress = { slotState.progress },
                        modifier = Modifier
                            .width(96.dp)
                            .height(4.dp)
                    )
                }

                is SlotUiState.Loaded -> Text(
                    text = "已加载 · ${slotState.durationMs} ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )

                is SlotUiState.Error -> Column {
                    Text(
                        text = "加载失败：${slotState.message}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    TextButton(onClick = onRetry) {
                        Text("重试", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompareControls(
    mode: ViewMode,
    syncEnabled: Boolean,
    onModeChange: (ViewMode) -> Unit,
    onSyncChange: (Boolean) -> Unit,
    onReset: () -> Unit,
    onFullscreen: () -> Unit
) {
    // 上下内边距 5dp，按钮 34dp，无多余提示语。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ViewMode.entries.forEach { candidate ->
                val selected = candidate == mode
                val buttonModifier = Modifier
                    .weight(1f)
                    .height(CONTROL_BUTTON_HEIGHT)
                val contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                if (selected) {
                    Button(
                        onClick = { onModeChange(candidate) },
                        modifier = buttonModifier,
                        contentPadding = contentPadding
                    ) {
                        Text(
                            text = candidate.label,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = { onModeChange(candidate) },
                        modifier = buttonModifier,
                        contentPadding = contentPadding
                    ) {
                        Text(
                            text = candidate.label,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("同步视角", style = MaterialTheme.typography.labelLarge)
            Switch(checked = syncEnabled, onCheckedChange = onSyncChange)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onReset, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = "重置视角",
                    modifier = Modifier.size(18.dp)
                )
            }
            TextButton(
                onClick = onFullscreen,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.height(CONTROL_BUTTON_HEIGHT)
            ) {
                Text("全屏", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ModelPickerDialog(
    slot: CompareSlot,
    models: List<ModelRecord>,
    onDismiss: () -> Unit,
    onPick: (ModelRecord) -> Unit,
    onOpenLibrary: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("为槽位 ${slot.wire} 选择模型") },
        text = {
            if (models.isEmpty()) {
                Column {
                    Text("模型库还是空的。")
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onOpenLibrary) { Text("去模型库导入") }
                }
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                    items(models, key = { it.id }) { record ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(record) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = record.displayName,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "${record.format.extension.uppercase()} · " +
                                        "${record.sizeBytes / (1024 * 1024)} MB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SourceBadge(record.source)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
