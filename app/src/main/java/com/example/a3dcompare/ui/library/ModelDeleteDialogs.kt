package com.example.a3dcompare.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.a3dcompare.data.model.ModelReference
import com.example.a3dcompare.data.model.ModelUsage

/**
 * 模型删除相关的三个弹窗。
 *
 * 分层原则：
 *  · 无引用 → 沿用原有的一次性确认，不打扰用户；
 *  · 有引用 → 引用保护弹窗，把「谁在用、是不是主模型、是不是某个 SKU 专属」讲清楚；
 *  · 解除关联后删除 → 再问一次，并明确列出不会删除的东西（商品 / SKU / 图片 / 其它模型）。
 */
@Composable
fun ModelDeleteDialogHost(
    state: DeleteDialogState,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit,
    onRequestDetachDelete: () -> Unit,
    onCancelDetachConfirm: () -> Unit,
    onConfirmDetachDelete: () -> Unit,
    onOpenProduct: (String) -> Unit,
) {
    when {
        state.checking -> CheckingDialog(state, onDismiss)

        // 引用关系未知（查询失败）时必须阻止删除，而不是当作「没有引用」
        state.usage == null -> InspectionFailedDialog(state, onDismiss)

        state.confirmingDetach -> DetachConfirmDialog(
            state = state,
            onCancel = onCancelDetachConfirm,
            onConfirm = onConfirmDetachDelete
        )

        state.isReferenced -> ReferenceGuardDialog(
            state = state,
            onDismiss = onDismiss,
            onRequestDetachDelete = onRequestDetachDelete,
            onOpenProduct = onOpenProduct
        )

        else -> PlainDeleteDialog(
            state = state,
            onDismiss = onDismiss,
            onConfirm = onConfirmDelete
        )
    }
}

@Composable
private fun CheckingDialog(state: DeleteDialogState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除「${state.model.displayName}」") },
        text = {
            Column {
                Text(
                    text = "正在检查该模型是否被商品使用…",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "检查完成前不会删除任何文件或记录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.error?.let { error ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun InspectionFailedDialog(state: DeleteDialogState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("无法确认引用关系") },
        text = {
            Column {
                Text(
                    text = state.error ?: "读取商品引用失败，已阻止删除。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "为保护商品数据，引用关系未知时不会删除任何文件或记录。请稍后重试。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        }
    )
}

@Composable
private fun PlainDeleteDialog(
    state: DeleteDialogState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除模型") },
        text = {
            Column {
                Text("将同时删除「${state.model.displayName}」的文件与记录，该操作不可撤销。")
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "该模型当前没有被任何商品引用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.error?.let { error ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (state.working) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !state.working) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.working) { Text("取消") }
        }
    )
}

@Composable
private fun ReferenceGuardDialog(
    state: DeleteDialogState,
    onDismiss: () -> Unit,
    onRequestDetachDelete: () -> Unit,
    onOpenProduct: (String) -> Unit
) {
    val usage = state.usage ?: ModelUsage.empty(state.model.id)
    val groups = usage.references.groupBy { it.productId }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("该模型正在被商品使用") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "「${state.model.displayName}」被 ${usage.productCount} 个商品引用" +
                        if (usage.variantReferenceCount > 0) {
                            "（其中 ${usage.variantReferenceCount} 条为 SKU 专属关联）"
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "直接删除会导致这些商品失去对应的 3D 模型。请先确认，或解除关联后再删除。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))

                groups.values.forEach { references ->
                    ReferenceProductCard(
                        references = references,
                        onOpenProduct = onOpenProduct
                    )
                    Spacer(Modifier.height(8.dp))
                }

                if (state.error != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (state.working) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onRequestDetachDelete,
                enabled = !state.working
            ) {
                Text("解除关联后删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.working) { Text("取消") }
        }
    )
}

/** 一个商品的所有引用（可能同时包含「商品级」与若干「SKU 专属」）。 */
@Composable
private fun ReferenceProductCard(
    references: List<ModelReference>,
    onOpenProduct: (String) -> Unit
) {
    val first = references.first()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = first.productTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = first.sourceLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = { onOpenProduct(first.productId) }) {
                Text("查看商品")
            }
        }

        references.forEach { reference ->
            Row(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = reference.scopeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = buildString {
                        if (reference.isPrimary) {
                            append("主展示模型 · ")
                        }
                        if (reference.isVariantLevel) {
                            append(reference.variantLabel ?: "未命名 SKU")
                            reference.variantSku?.let { append("（SKU：$it）") }
                        } else {
                            append("该商品整体关联")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DetachConfirmDialog(
    state: DeleteDialogState,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    val usage = state.usage ?: ModelUsage.empty(state.model.id)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("解除关联并删除？") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "将先解除「${state.model.displayName}」与 ${usage.productCount} 个商品的关联，" +
                        "确认没有剩余引用后再删除模型文件。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(10.dp))
                BulletLine("商品、SKU、商品图片都不会被删除，只是失去这个 3D 模型的关联。")
                BulletLine("若解除的是商品主模型，会自动改选该商品其它已关联的模型；没有其它模型时置空。")
                BulletLine("只影响指向该模型的关联，其它 SKU 的专属模型保持不变。")
                if (usage.primaryReferenceCount > 0) {
                    BulletLine("其中 ${usage.primaryReferenceCount} 条是商品的主展示模型。")
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "模型文件删除后不可恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                if (state.error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (state.working) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !state.working) {
                Text("确认解除并删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = !state.working) { Text("返回") }
        }
    )
}

@Composable
private fun BulletLine(text: String) {
    Row(Modifier.padding(top = 6.dp)) {
        Text(
            text = "•",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = text,
            modifier = Modifier.padding(start = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
