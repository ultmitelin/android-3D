package com.example.a3dcompare.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.core.Formatters
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.data.showcase.ShowcaseItem
import com.example.a3dcompare.ui.components.CompareGlyph
import com.example.a3dcompare.ui.components.EmptyState
import com.example.a3dcompare.ui.components.MessageBanner
import com.example.a3dcompare.ui.components.ScreenHeader

/**
 * 首页：应用概览 + 三个主入口 + 最近查看 + 在线示例（按需下载）。
 */
@Composable
fun HomeScreen(
    container: AppContainer,
    onOpenCompare: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenGenerate: () -> Unit,
    onOpenProducts: () -> Unit,
    onOpenProfile: () -> Unit,
    modifier: Modifier = Modifier
) {
    val viewModel: HomeViewModel = viewModel(
        factory = HomeViewModel.factory(container.modelRepository, container.showcaseRepository)
    )
    val state by viewModel.uiState.collectAsState()

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                ScreenHeader(
                    title = "3DCompare",
                    subtitle = "商品 3D 模型展示与并排对比"
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatChip("模型", "${state.stats.count} 个")
                    StatChip("占用", Formatters.fileSize(state.stats.totalBytes))
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onOpenCompare, modifier = Modifier.weight(1f)) {
                    CompareGlyph(color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.height(0.dp))
                    Text("  开始对比")
                }
                OutlinedButton(onClick = onOpenLibrary, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text("  导入模型")
                }
            }
        }

        item {
            OutlinedButton(
                onClick = onOpenGenerate,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Text("  AI 生成 3D 模型")
            }
        }

        item {
            OutlinedButton(
                onClick = onOpenProducts,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.ShoppingCart, contentDescription = null)
                Text("  商品库（管理商品并关联 3D 模型）")
            }
        }

        if (state.message != null) {
            item {
                MessageBanner(
                    message = state.message!!,
                    onDismiss = viewModel::dismissMessage
                )
            }
        }

        item {
            Text(
                text = "最近查看",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (state.recent.isEmpty()) {
            item {
                EmptyState(
                    title = "还没有查看记录",
                    description = "从模型库选择两个模型开始对比，之后这里会显示最近使用过的模型。",
                    actionLabel = "去模型库",
                    onAction = onOpenLibrary
                )
            }
        } else {
            items(state.recent, key = { it.id }) { record ->
                RecentModelCard(record = record)
            }
        }

        // 在线示例区域暂不展示（详见 HomeViewModel.SHOWCASE_ENABLED），
        // 打开开关后整块（标题 / 加载态 / 列表、「下载并添加」按钮）一起回来。
        if (HomeViewModel.SHOWCASE_ENABLED) {
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "在线示例",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "按需下载，不会在启动时批量加载；下载地址可在「我的」中修改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (state.showcaseError != null) {
                item {
                    EmptyState(
                        title = "示例目录不可用",
                        description = state.showcaseError!!,
                        actionLabel = "重试",
                        onAction = viewModel::loadCatalog
                    )
                }
            }

            if (state.loadingCatalog && state.showcase.isEmpty()) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            }

            items(state.showcase, key = { it.id }) { item ->
                val installing = state.installingId == item.id
                ShowcaseCard(
                    item = item,
                    installing = installing,
                    progress = if (installing) state.installProgress else 0f,
                    downloadedBytes = if (installing) state.installDownloadedBytes else 0L,
                    enabled = state.installingId == null,
                    onInstall = { viewModel.installShowcase(item) }
                )
            }
        }

        // 「我的」从底部 Tab 移到这里：作为二级页面，不占底部导航位置
        item {
            Spacer(Modifier.height(6.dp))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenProfile),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        Text(
                            text = "我的",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "AI 服务配置、默认偏好与本地缓存管理",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "›",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun StatChip(label: String, value: String) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "  $value",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun RecentModelCard(record: ModelRecord) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Home,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = record.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "${record.source.label} · ${Formatters.fileSize(record.sizeBytes)} · " +
                        Formatters.relativeTime(record.lastOpenedAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ShowcaseCard(
    item: ShowcaseItem,
    installing: Boolean,
    progress: Float,
    downloadedBytes: Long,
    enabled: Boolean,
    onInstall: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = "${item.category} · 约 ${item.approxSizeMb} MB",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (installing) {
                    Text(
                        // 总长度未知（chunked / 压缩传输）时显示已下载体积，避免一直停在 0%
                        text = if (progress > 0f) {
                            "${(progress * 100).toInt()}%"
                        } else {
                            Formatters.fileSize(downloadedBytes)
                        },
                        style = MaterialTheme.typography.labelLarge
                    )
                } else {
                    TextButton(onClick = onInstall, enabled = enabled) {
                        Text("下载并添加")
                    }
                }
            }
            if (installing) {
                Spacer(Modifier.height(8.dp))
                if (progress > 0f) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    // 不确定进度：用同一控件的不定态，避免用户以为卡死
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            if (item.description.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
