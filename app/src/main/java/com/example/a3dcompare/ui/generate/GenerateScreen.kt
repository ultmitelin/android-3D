package com.example.a3dcompare.ui.generate

import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.core.Formatters
import com.example.a3dcompare.ui.components.EmptyState
import com.example.a3dcompare.ui.components.ScreenHeader
import com.example.a3dcompare.ui.components.SourceBadge
import java.io.File

/** 与代理端 IMAGE_MAX_BYTES、ProxyAi3dGenerationService.MAX_IMAGE_BYTES 保持一致。 */
private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

/**
 * AI 生成页。
 *
 * 明确区分三种情况：
 *  1. 未配置后端 -> 顶部提示 + 「去配置」入口，提交按钮禁用，不会产生假请求；
 *  2. 已配置 -> 提交后进入真实的状态机（提交 / 排队 / 生成中 / 下载 / 成功 / 失败）；
 *  3. 图片生成 3D -> 展示为「预留能力」，点击给出明确说明，而不是静默失败。
 */
@Composable
fun GenerateScreen(
    container: AppContainer,
    onOpenProfile: () -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier
) {
    val viewModel: GenerateViewModel = viewModel(
        factory = GenerateViewModel.factory(
            serviceFactory = container.aiServiceFactory,
            downloader = container.modelDownloader,
            repository = container.modelRepository,
            settings = container.settingsRepository,
            cacheDir = File(container.modelFileStore.modelsDir.parentFile, "ai-cache")
        )
    )
    val state by viewModel.uiState.collectAsState()

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            ScreenHeader(
                title = "AI 生成 3D",
                subtitle = "文本描述 → 3D 模型；成功后自动下载并存入模型库"
            )
        }

        if (!state.aiConfigured) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                    )
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = "尚未配置 AI 3D 生成服务",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = state.configurationHint
                                ?: "请在个人中心填写后端代理地址与访问令牌。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = onOpenProfile) { Text("去配置") }
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = state.prompt,
                onValueChange = viewModel::setPrompt,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("模型描述") },
                placeholder = { Text("例如：一双白色低帮帆布鞋，鞋带细节清晰，适合电商展示") },
                minLines = 3,
                maxLines = 6,
                enabled = state.generation !is GenerationUiState.Submitting
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = viewModel::submit,
                    enabled = state.aiConfigured &&
                        state.prompt.isNotBlank() &&
                        state.generation !is GenerationUiState.Submitting &&
                        state.generation !is GenerationUiState.Running &&
                        state.generation !is GenerationUiState.Downloading,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("开始生成")
                }
                if (state.generation !is GenerationUiState.Idle) {
                    OutlinedButton(onClick = viewModel::cancel) { Text("取消") }
                }
            }
        }

        item {
            GenerationStatusCard(
                state = state.generation,
                onReset = viewModel::reset,
                onOpenProfile = onOpenProfile,
                onOpenLibrary = onOpenLibrary
            )
        }

        item {
            ImageTo3dCard(
                state = state,
                onPick = viewModel::selectImage,
                onClear = viewModel::clearImage,
                onSubmit = viewModel::submitImage
            )
        }

        item {
            Text(
                text = "生成历史（本地模型库中的 AI 模型）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (state.history.isEmpty()) {
            item {
                EmptyState(
                    title = "还没有 AI 生成的模型",
                    description = "成功生成的模型会自动出现在这里，也可以随时在模型库中找到。"
                )
            }
        } else {
            items(state.history, key = { it.id }) { record ->
                Card(shape = RoundedCornerShape(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(record.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "${Formatters.fileSize(record.sizeBytes)} · " +
                                    Formatters.dateTime(record.createdAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!record.note.isNullOrBlank()) {
                                Text(
                                    text = record.note,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        SourceBadge(record.source)
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageTo3dCard(
    state: GenerateUiState,
    onPick: (bytes: ByteArray, mime: String, name: String) -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit
) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }

    // 用 GetContent 而不是 PickVisualMedia：后者需要较新的 activity 版本，
    // GetContent 在任一再上都是稳定的，且能直接拿到 Uri。
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        error = null
        val read = runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("无法读取图片内容")
            val mime = context.contentResolver.getType(uri) ?: "image/png"
            Triple(bytes, mime, displayNameOf(context, uri))
        }
        read.fold(
            onSuccess = { (bytes, mime, name) ->
                if (bytes.size > MAX_IMAGE_BYTES) {
                    error = "图片过大（${bytes.size / 1024 / 1024.0f} MB），上限 8 MB"
                } else {
                    onPick(bytes, mime, name)
                }
            },
            onFailure = { error = "读取图片失败：${it.message}" }
        )
    }

    val busy = state.generation is GenerationUiState.Submitting ||
        state.generation is GenerationUiState.Running ||
        state.generation is GenerationUiState.Downloading

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = "图片生成 3D",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = state.imageTo3dNotice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val image = state.image
            if (image != null) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ImagePreview(image)
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = image.name,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2
                        )
                        Text(
                            text = "${Formatters.fileSize(image.sizeBytes.toLong())} · ${image.mime}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onClear, enabled = !busy) { Text("移除") }
                }
            }

            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = error!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { picker.launch("image/*") },
                    enabled = !busy
                ) {
                    Text(if (image == null) "选择图片" else "换一张")
                }
                Button(
                    onClick = onSubmit,
                    enabled = state.aiConfigured && image != null && !busy
                ) {
                    Text("用图片生成")
                }
            }
        }
    }
}

@Composable
private fun ImagePreview(image: SelectedImage) {
    // 用内置 BitmapFactory 而不是引入图片库：只为了 96dp 的预览，
    // 多一个 Coil 依赖不划算。inSampleSize 防止大图 OOM。
    val bitmap = remember(image) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) {
                sample *= 2
            }
            BitmapFactory.decodeByteArray(
                image.bytes, 0, image.bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }.getOrNull()
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(96.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    }
}

/** 从 content Uri 拿真实文件名；拿不到就用路径尾部。 */
private fun displayNameOf(context: android.content.Context, uri: Uri): String {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) {
                        cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "upload.png"
}

@Composable
private fun GenerationStatusCard(
    state: GenerationUiState,
    onReset: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenLibrary: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            when (state) {
                GenerationUiState.Idle -> {
                    Text(
                        text = "等待提交",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                GenerationUiState.Submitting -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.height(18.dp))
                        Spacer(Modifier.height(0.dp))
                        Text("  正在提交任务…", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                is GenerationUiState.Running -> {
                    Text(state.statusText, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "任务 ID：${state.taskId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    if (state.progress == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(
                        text = "每 2 秒轮询一次，取消后停止请求",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                is GenerationUiState.Downloading -> {
                    Text("生成完成，正在下载模型…", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                is GenerationUiState.Succeeded -> {
                    Text(
                        text = "已保存到模型库",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = state.record.displayName,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenLibrary) { Text("去模型库查看") }
                        TextButton(onClick = onReset) { Text("再生成一个") }
                    }
                }

                is GenerationUiState.Failed -> {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.needsConfiguration) {
                            Button(onClick = onOpenProfile) { Text("去配置") }
                        }
                        TextButton(onClick = onReset) { Text("重置状态") }
                    }
                }
            }
        }
    }
}
