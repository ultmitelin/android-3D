package com.example.a3dcompare.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.core.Formatters
import com.example.a3dcompare.data.files.DemoModelFactory
import com.example.a3dcompare.data.model.ModelOrientation
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.ui.components.EmptyState
import com.example.a3dcompare.ui.components.MessageBanner
import com.example.a3dcompare.ui.components.ScreenHeader
import com.example.a3dcompare.ui.components.SourceBadge

/**
 * 模型库：搜索 / 分类 / 导入 / 删除 / 收藏。
 *
 * 导入只走本地文件（SAF OpenMultipleDocuments），不需要任何存储权限；
 * 支持 .glb 与 .gltf（后者若引用外部 .bin 会给出告警）。
 *
 * 删除：本页只负责「发起 + 展示」。能不能删由 ModelRepository 统一裁决，
 * 被商品引用时弹引用保护弹窗（可查看商品 / 解除关联后删除）。
 */
@Composable
fun LibraryScreen(
    container: AppContainer,
    onOpenCompare: () -> Unit,
    onOpenProduct: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: LibraryViewModel = viewModel(
        factory = LibraryViewModel.factory(repository = container.modelRepository)
    )
    val state by viewModel.uiState.collectAsState()

    var pendingSettings by remember { mutableStateOf<ModelRecord?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.importUris(uris)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            ScreenHeader(
                title = "模型库",
                subtitle = "本地模型全部保存在应用私有目录，删除时会同时清理文件与记录"
            )
            Spacer(Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        importLauncher.launch(
                            arrayOf(
                                "model/gltf-binary",
                                "model/gltf+json",
                                "application/octet-stream"
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text("  导入 GLB/GLTF")
                }
                TextButton(
                    onClick = { viewModel.addDemoModel(DemoModelFactory.DemoShape.CUBE) },
                    enabled = !state.importing
                ) {
                    Text("添加示例")
                }
            }

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("搜索模型名称或标签") },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null)
                }
            )

            if (state.categories.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = state.category == null,
                            onClick = { viewModel.setCategory(null) },
                            label = { Text("全部") }
                        )
                    }
                    items(state.categories, key = { it }) { category ->
                        FilterChip(
                            selected = state.category == category,
                            onClick = { viewModel.setCategory(category) },
                            label = { Text(category) }
                        )
                    }
                }
            }

            if (state.importing || state.exporting) {
                Spacer(Modifier.height(10.dp))
                // 本地导入 / 导出很快且无法预估耗时，用不定态进度，避免看起来像卡死
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = state.busyLabel ?: "正在处理…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (state.message != null) {
                Spacer(Modifier.height(10.dp))
                MessageBanner(message = state.message!!, onDismiss = viewModel::dismissMessage)
            }
        }

        if (state.isEmpty) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                EmptyState(
                    title = if (state.query.isBlank()) "模型库还是空的" else "没有匹配的模型",
                    description = if (state.query.isBlank()) {
                        "可以导入本地 .glb/.gltf，或先添加一个内置示例模型；" +
                            "也可以在首页按需下载在线示例。"
                    } else {
                        "换个关键词试试，或清空搜索条件。"
                    },
                    actionLabel = "查看对比页",
                    onAction = onOpenCompare
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = 16.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.models, key = { it.id }) { record ->
                    ModelCard(
                        record = record,
                        usageCount = state.usageCountOf(record.id),
                        exporting = state.exporting,
                        onDelete = { viewModel.requestDelete(record) },
                        onToggleFavorite = { viewModel.toggleFavorite(record) },
                        onEditCategory = { pendingSettings = record },
                        onExport = { viewModel.exportModel(record) }
                    )
                }
            }
        }
    }

    state.deleteDialog?.let { dialog ->
        ModelDeleteDialogHost(
            state = dialog,
            onDismiss = viewModel::dismissDeleteDialog,
            onConfirmDelete = viewModel::confirmDelete,
            onRequestDetachDelete = viewModel::requestDetachDelete,
            onCancelDetachConfirm = viewModel::cancelDetachConfirm,
            onConfirmDetachDelete = viewModel::confirmDetachDelete,
            onOpenProduct = { productId ->
                viewModel.dismissDeleteDialog()
                onOpenProduct(productId)
            }
        )
    }

    pendingSettings?.let { record ->
        ModelSettingsDialog(
            record = record,
            existingCategories = state.categories,
            onDismiss = { pendingSettings = null },
            onConfirm = { category, orientation ->
                viewModel.applySettings(record, category, orientation)
                pendingSettings = null
            }
        )
    }

}

/**
 * 模型设置弹窗：分类 + 朝向。
 *
 * 分类：提供常用分类快捷项（与示例目录的分类保持一致）+ 自由输入，
 * 避免用户面对空输入框不知道该填什么。
 *
 * 朝向：本地导入的模型没有任何元数据能体现它是否摆歪了，而部分第三方生成结果
 * （典型如 Tripo）默认就有 90° 偏移。这里提供「Y 轴 +90°」一键修正，
 * 也可以直接填任意三元组；留空表示不旋转。
 */
@Composable
private fun ModelSettingsDialog(
    record: ModelRecord,
    existingCategories: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (category: String, orientation: String) -> Unit
) {
    var category by remember(record.id) { mutableStateOf(record.category) }
    var orientation by remember(record.id) { mutableStateOf(record.orientation.orEmpty()) }

    val suggestions = remember(existingCategories) {
        (existingCategories + PRESET_CATEGORIES).distinct()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模型设置") },
        text = {
            Column {
                Text(
                    text = record.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("分类") }
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(suggestions, key = { it }) { candidate ->
                        FilterChip(
                            selected = candidate == category,
                            onClick = { category = candidate },
                            label = { Text(candidate) }
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = orientation,
                    onValueChange = { orientation = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("朝向（orientation）") },
                    placeholder = { Text("留空表示不旋转") },
                    isError = orientation.trim().isNotEmpty() &&
                        !ModelOrientation.isValid(orientation)
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            orientation = ModelOrientation.rotateYaw(
                                current = orientation,
                                degrees = 90f
                            )
                        }
                    ) { Text("Y 轴 +90°") }
                    OutlinedButton(onClick = { orientation = "" }) { Text("重置") }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(category, orientation) },
                enabled = category.trim().isNotEmpty()
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/** 与示例目录 / AI 生成保持一致的内置分类，仅作为输入建议。 */
private val PRESET_CATEGORIES = listOf("鞋服", "家具", "数码", "精选", "AI 生成", "示例", "未分类")

@Composable
private fun ModelCard(
    record: ModelRecord,
    usageCount: Int,
    exporting: Boolean,
    onDelete: () -> Unit,
    onToggleFavorite: () -> Unit,
    onEditCategory: () -> Unit,
    onExport: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
        )
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = record.displayName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                SourceBadge(record.source)
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = Icons.Filled.Star,
                        contentDescription = if (record.favorite) "取消收藏" else "收藏",
                        tint = if (record.favorite) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            Text(
                text = buildString {
                    append(record.format.extension.uppercase())
                    append(" · ")
                    append(Formatters.fileSize(record.sizeBytes))
                    append(" · 导入于 ")
                    append(Formatters.dateTime(record.createdAt))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = "文件名：${record.storedFileName}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // 引用状态：被商品使用时提前告知，避免用户点开删除才发现删不掉
            if (usageCount > 0) {
                Text(
                    text = "被 $usageCount 个商品引用，删除前需先解除关联",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    fontWeight = FontWeight.Medium
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onEditCategory) {
                    Text(
                        text = "分类：${record.category}",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (record.hasOrientation) {
                    Text(
                        text = "朝向：${record.orientation}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onExport, enabled = !exporting) {
                    Text("导出到本地", style = MaterialTheme.typography.labelMedium)
                }
            }

            if (record.tags.isNotEmpty()) {
                Text(
                    text = "标签：${record.tags.joinToString(" / ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (record.importWarning != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "⚠ ${record.importWarning}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
