package com.example.a3dcompare.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.core.Formatters
import com.example.a3dcompare.data.settings.AppSettings
import com.example.a3dcompare.ui.components.InfoLine
import com.example.a3dcompare.ui.components.MessageBanner
import com.example.a3dcompare.ui.components.ScreenHeader
import com.example.a3dcompare.webengine.bridge.ViewMode

/**
 * 个人中心：AI 服务配置、示例源、默认视图偏好、缓存治理、版本信息。
 *
 * 注意：这里保存的 API 令牌只用于访问「你自己的后端代理」，第三方模型服务的密钥
 * 应当保存在后端。代码中没有任何内置密钥。
 */
@Composable
fun ProfileScreen(
    container: AppContainer,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    val viewModel: ProfileViewModel = viewModel(
        factory = ProfileViewModel.factory(
            repository = container.modelRepository,
            settings = container.settingsRepository,
            showcase = container.showcaseRepository
        )
    )
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var baseUrlInput by remember { mutableStateOf(state.settings.aiBaseUrl) }
    var tokenInput by remember { mutableStateOf(state.settings.aiApiKey) }
    var modelHintInput by remember { mutableStateOf(state.settings.aiModelHint) }
    var showcaseInput by remember { mutableStateOf(state.settings.showcaseBaseUrl) }
    var tokenVisible by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }

    val versionName = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (error: Exception) {
            null
        } ?: "-"
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            // 二级页面：不占底部 Tab，提供显式返回（系统返回键同样生效）
            if (onBack != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回首页"
                        )
                    }
                    Text(
                        text = "返回首页",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            ScreenHeader(
                title = "我的",
                subtitle = "服务配置、默认偏好与本地缓存管理"
            )
        }

        if (state.message != null) {
            item {
                MessageBanner(message = state.message!!, onDismiss = viewModel::dismissMessage)
            }
        }

        item {
            SectionCard(title = "AI 3D 生成服务") {
                Text(
                    text = "填写后端代理地址与访问令牌。第三方 API Key 不应写入 APK，" +
                        "推荐由后端持有并在此仅配置代理地址。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = baseUrlInput,
                    onValueChange = { baseUrlInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("后端地址（https://...）") },
                    placeholder = { Text("例如 https://api.example.com") }
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("访问令牌") },
                    visualTransformation = if (tokenVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { tokenVisible = !tokenVisible }) {
                            Text(if (tokenVisible) "隐藏" else "显示")
                        }
                    }
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = modelHintInput,
                    onValueChange = { modelHintInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("模型标识（可选，随请求下发）") }
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            viewModel.saveAiConfig(baseUrlInput, tokenInput, modelHintInput)
                        }
                    ) { Text("保存配置") }
                    OutlinedButton(
                        onClick = {
                            viewModel.clearAiConfig()
                            baseUrlInput = ""
                            tokenInput = ""
                            modelHintInput = ""
                        }
                    ) { Text("清除") }
                }
                Spacer(Modifier.height(6.dp))
                InfoLine("当前状态", if (state.settings.isAiConfigured) "已配置" else "未配置")
                InfoLine("令牌", state.settings.maskedApiKey)
            }
        }

        item {
            SectionCard(title = "在线示例源") {
                Text(
                    text = "首页「在线示例」会从这个地址按需下载 .glb。若仓库迁移或需要走 CDN，" +
                        "在此修改即可（不必重新打包）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = showcaseInput,
                    onValueChange = { showcaseInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Base URL") }
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { viewModel.saveShowcaseBase(showcaseInput) }) {
                        Text("保存")
                    }
                    OutlinedButton(
                        onClick = {
                            showcaseInput = AppSettings.DEFAULT_SHOWCASE_BASE_URL
                            viewModel.saveShowcaseBase(showcaseInput)
                        }
                    ) { Text("恢复默认") }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { viewModel.testShowcaseSource() },
                    enabled = !state.checkingSource,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (state.checkingSource) "正在检查…" else "测试示例源是否可用")
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "会拿目录里的第一个模型做一次真实请求，明确区分「地址错 / 路径不存在 / " +
                        "网络不通 / 返回的不是模型」。首页下载失败时先点这里。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            SectionCard(title = "默认偏好") {
                Text("默认视图模式", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ViewMode.entries.forEach { mode ->
                        FilterChip(
                            selected = ViewMode.fromStored(state.settings.defaultViewMode) == mode,
                            onClick = { viewModel.setDefaultViewMode(mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("默认同步视角", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "两个模型共用同一相机，拖动任一侧另一侧跟随",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.settings.syncByDefault,
                        onCheckedChange = viewModel::setSyncByDefault
                    )
                }
            }
        }

        item {
            SectionCard(title = "模型缓存") {
                InfoLine("模型数量", "${state.stats.count} 个")
                InfoLine("记录体积", Formatters.fileSize(state.stats.totalBytes))
                InfoLine("目录实际占用", Formatters.fileSize(state.directoryBytes))
                if (state.stats.totalBytes != state.directoryBytes) {
                    Text(
                        text = "记录体积与目录占用不一致，可能存在孤儿文件，建议执行一次检查清理。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = viewModel::refreshStorageUsage,
                        enabled = !state.busy
                    ) { Text("刷新") }
                    Button(
                        onClick = viewModel::cleanupOrphans,
                        enabled = !state.busy
                    ) { Text("检查并清理") }
                }
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = { confirmClearAll = true },
                    enabled = !state.busy
                ) {
                    Text("清空全部模型", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        item {
            SectionCard(title = "关于") {
                InfoLine("应用", "3DCompare")
                InfoLine("版本", versionName)
                InfoLine("3D 引擎", "WebView + Three.js + model-viewer")
                InfoLine("模型存储", "私有目录 filesDir/models")
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "外部依赖说明：\n" +
                        "· AI 生成需要自建后端代理（协议见项目根目录 AI_PROXY.md）；\n" +
                        "· 在线示例需要能访问示例 Base URL；\n" +
                        "· 其余功能（导入、对比、三视图、缓存管理）完全离线可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("清空全部模型？") },
            text = {
                Text(
                    "会删除所有模型文件与数据库记录，该操作不可撤销。" +
                        "\n\n仍被商品引用的模型会被自动跳过（不会破坏商品关联），" +
                        "需要在模型库中逐个解除关联后删除。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearAll = false
                        viewModel.deleteAllModels()
                    }
                ) { Text("确认清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}
