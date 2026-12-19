package com.example.a3dcompare.ui.product

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.Product
import com.example.a3dcompare.ui.compare.CompareSelection
import com.example.a3dcompare.ui.components.CompareGlyph
import com.example.a3dcompare.ui.components.EmptyState
import com.example.a3dcompare.ui.components.MessageBanner
import com.example.a3dcompare.ui.components.ScreenHeader
import com.example.a3dcompare.webengine.bridge.CompareSlot

/**
 * 商品库列表。
 *
 * 无状态（state + 回调）：ViewModel 由外层 [ProductSection] 持有，
 * 这样「列表 → 详情 → 编辑」共享同一个实例，返回时列表的搜索条件不会丢。
 */
@Composable
fun ProductListScreen(
    state: ProductUiState,
    compareSelection: CompareSelection,
    onQueryChange: (String) -> Unit,
    onPlatformChange: (CommercePlatform?) -> Unit,
    onOpenProduct: (String) -> Unit,
    onAddProduct: () -> Unit,
    onDeleteProduct: (Product) -> Unit,
    onDismissMessage: () -> Unit,
    onOpenModelLibrary: () -> Unit,
    onToggleCompare: (Product) -> Unit,
    onStartCompare: () -> Unit,
    onCancelCompare: () -> Unit,
    onRemoveFromCompare: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingDelete by remember { mutableStateOf<Product?>(null) }

    Column(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    ScreenHeader(
                        title = "商品库",
                        subtitle = "录入商品后可关联已有 3D 模型，用于并排对比"
                    )
                }
                IconButton(onClick = onAddProduct) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "添加商品",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = state.query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("搜索商品名称、品牌或标签") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) }
            )

            Spacer(Modifier.height(8.dp))

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = state.platform == null,
                        onClick = { onPlatformChange(null) },
                        label = { Text("全部平台") }
                    )
                }
                items(CommercePlatform.entries.toList(), key = { it.name }) { platform ->
                    FilterChip(
                        selected = state.platform == platform,
                        onClick = { onPlatformChange(platform) },
                        label = { Text(platform.label) }
                    )
                }
            }

            if (state.isBusy) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.busyLabel.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (state.message != null) {
                Spacer(Modifier.height(8.dp))
                MessageBanner(message = state.message!!, onDismiss = onDismissMessage)
            }

            // 选择比较商品时出现的操作栏：两次选择后才允许开始比较
            if (compareSelection.a != null || compareSelection.b != null) {
                Spacer(Modifier.height(10.dp))
                CompareSelectionBar(
                    selection = compareSelection,
                    onStartCompare = onStartCompare,
                    onCancel = onCancelCompare,
                    onRemove = onRemoveFromCompare
                )
            }

            Spacer(Modifier.height(12.dp))
        }

        when {
            state.loading -> ProductListSkeleton(
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            state.isEmpty -> Column(Modifier.padding(horizontal = 16.dp)) {
                EmptyState(
                    title = if (state.query.isBlank() && state.platform == null) {
                        "商品库还是空的"
                    } else {
                        "没有匹配的商品"
                    },
                    description = if (state.query.isBlank() && state.platform == null) {
                        "先添加一件商品（名称必填），再为它关联模型库里的 3D 模型，就能开始比较了。"
                    } else {
                        "换个关键词，或把平台筛选切回「全部平台」。"
                    },
                    actionLabel = if (state.query.isBlank() && state.platform == null) {
                        "添加商品"
                    } else {
                        "查看模型库"
                    },
                    onAction = {
                        if (state.query.isBlank() && state.platform == null) {
                            onAddProduct()
                        } else {
                            onOpenModelLibrary()
                        }
                    }
                )
            }

            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.products, key = { it.id }) { product ->
                    ProductCard(
                        product = product,
                        imagePath = state.imageOf(product.id),
                        compareSlot = compareSelection.slotOf(product.id),
                        onClick = { onOpenProduct(product.id) },
                        onToggleCompare = { onToggleCompare(product) },
                        onDelete = { pendingDelete = product }
                    )
                }
            }
        }
    }

    pendingDelete?.let { product ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除商品") },
            text = {
                Text(
                    "将删除「${product.title}」及其 SKU、素材与模型关联记录。\n\n" +
                        "已关联的 3D 模型本身**不会**被删除，仍保留在模型库中。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProduct(product)
                        pendingDelete = null
                    }
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ProductCard(
    product: Product,
    imagePath: String?,
    compareSlot: CompareSlot?,
    onClick: () -> Unit,
    onToggleCompare: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = ProductCardShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
        )
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            LocalProductImage(
                path = imagePath,
                modifier = Modifier.size(64.dp)
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = product.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2
                )
                Spacer(Modifier.height(4.dp))
                ProductMetaLine(product)
                Spacer(Modifier.height(6.dp))
                PriceText(priceMinor = product.priceMinor, currency = product.currency)
                if (product.tags.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    TagRow(product.tags, max = 3)
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(onClick = onToggleCompare) {
                    if (compareSlot != null) {
                        CompareGlyph(color = MaterialTheme.colorScheme.primary)
                    } else {
                        CompareGlyph(color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    text = compareSlot?.wire ?: "比较",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (compareSlot != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "删除商品",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/**
 * 比较选择栏。
 *
 * 交互：点卡片的「比较」→ 依次填入 A / B，两槽都满后才允许开始比较；
 * 每一步都可以单独取消或整体取消，不会影响列表的搜索与筛选状态。
 */
@Composable
private fun CompareSelectionBar(
    selection: CompareSelection,
    onStartCompare: () -> Unit,
    onCancel: () -> Unit,
    onRemove: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = ProductCardShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        )
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = "商品比较",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            SelectionLine(label = "A", product = selection.a, onRemove = onRemove)
            SelectionLine(label = "B", product = selection.b, onRemove = onRemove)
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onStartCompare,
                    enabled = selection.isComplete,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (selection.isComplete) "开始比较" else "再选一个商品")
                }
                TextButton(onClick = onCancel) { Text("取消") }
            }
        }
    }
}

@Composable
private fun SelectionLine(label: String, product: Product?, onRemove: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.size(6.dp))
        Text(
            text = product?.title ?: "未选择",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = if (product == null) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (product != null) {
            IconButton(
                onClick = { onRemove(product.id) },
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "取消选择",
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
