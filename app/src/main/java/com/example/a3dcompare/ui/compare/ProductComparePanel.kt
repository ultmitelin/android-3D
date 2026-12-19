package com.example.a3dcompare.ui.compare

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.a3dcompare.data.commerce.CommerceRules
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.ui.product.LocalProductImage
import com.example.a3dcompare.ui.product.PlatformBadge
import com.example.a3dcompare.webengine.bridge.CompareSlot

/** 任何一侧缺数据时统一显示这个文案，绝不用默认值或推测值填充。 */
internal const val NO_DATA = "暂无数据"

/**
 * 商品信息对照面板。
 *
 * 设计取舍：
 *  · 只有载入了商品才渲染（[CompareUiState.hasProducts]），纯模型对比时整块不出现，
 *    原有体验零变化；
 *  · 所属信息区是图片区下方的**一长页**（外层滚动），因此默认展开：
 *    打开就是完整卡片 + 属性表，向下滑即可看全部，不用先点「展开规格」；
 *    （收起态仍保留，只显示两行极简摘要，想多留空间给视口时可用）
 *  · 商品信息与模型参数分两块展示，模型加载失败也不会吞掉商品信息。
 */
@Composable
fun ProductComparePanel(
    state: CompareUiState,
    onSelectVariant: (slot: CompareSlot, productId: String, variantId: String?) -> Unit,
    onChooseModel: (slot: CompareSlot, modelId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.hasProducts) {
        return
    }

    var expanded by rememberSaveable { mutableStateOf(true) }
    val loading = state.productA?.loading == true || state.productB?.loading == true

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "商品对比",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.width(8.dp))
            if (loading) {
                Text(
                    text = "载入中…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = if (expanded) "收起" else "展开规格",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ProductSummaryCard(
                    label = "A",
                    slot = CompareSlot.A,
                    context = state.productA,
                    model = state.modelA,
                    onSelectVariant = onSelectVariant,
                    onChooseModel = onChooseModel,
                    modifier = Modifier.weight(1f)
                )
                ProductSummaryCard(
                    label = "B",
                    slot = CompareSlot.B,
                    context = state.productB,
                    model = state.modelB,
                    onSelectVariant = onSelectVariant,
                    onChooseModel = onChooseModel,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            // 折叠态：每侧一行，不带图片（图片在展开后的卡片里）
            CompactProductLine("A", state.productA, state.modelA)
            CompactProductLine("B", state.productB, state.modelB)
        }

        if (expanded) {
            Spacer(Modifier.height(8.dp))
            // 不限高、不在内部滚动：纵向滚动统一由外层信息区负责，避免嵌套抢手势
            ProductAttributeTable(
                a = state.productA,
                b = state.productB
            )
        }

        Spacer(Modifier.height(4.dp))
    }
}

/**
 * 折叠态的极简单行摘要。
 *
 * 刻意不带图片：对比页最稀缺的资源是 3D 视口，商品图在展开态的卡片里看。
 */
@Composable
private fun CompactProductLine(
    label: String,
    context: CompareProductContext?,
    model: ModelRecord?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = context?.titleOrPlaceholder ?: "未选择",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = context?.priceText ?: NO_DATA,
            style = MaterialTheme.typography.labelSmall,
            color = if (context?.priceMinor == null) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1
        )
        Spacer(Modifier.width(6.dp))
        // 一眼看出这一侧有没有可用的 3D
        val modelTag = when {
            context == null -> ""
            context.missing -> "已删除"
            model != null -> "3D"
            context.requiresModelChoice -> "待选模型"
            context.modelError != null -> "模型失效"
            else -> "无模型"
        }
        if (modelTag.isNotEmpty()) {
            Text(
                text = modelTag,
                style = MaterialTheme.typography.labelSmall,
                color = if (model != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ProductSummaryCard(
    label: String,
    slot: CompareSlot,
    context: CompareProductContext?,
    model: ModelRecord?,
    onSelectVariant: (slot: CompareSlot, productId: String, variantId: String?) -> Unit,
    onChooseModel: (slot: CompareSlot, modelId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
        )
    ) {
        Column(Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(6.dp))
                if (context != null && !context.missing) {
                    PlatformBadge(context.platform)
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(verticalAlignment = Alignment.Top) {
                LocalProductImage(
                    path = context?.imagePath,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = context?.titleOrPlaceholder ?: "未选择商品",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val brand = context?.brand
                    if (!brand.isNullOrBlank()) {
                        Text(
                            text = brand,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = context?.priceText ?: NO_DATA,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (context?.priceMinor == null) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (context != null) {
                Spacer(Modifier.height(4.dp))
                if (context.variants.isEmpty()) {
                    Text(
                        text = "无 SKU",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    SkuSelector(
                        context = context,
                        slot = slot,
                        onSelectVariant = onSelectVariant
                    )
                }
                ModelStatusLine(
                    context = context,
                    model = model,
                    slot = slot,
                    onChooseModel = onChooseModel
                )
            }
        }
    }
}

/** SKU 下拉：第一项固定为「商品默认」，其余为该商品的全部 SKU。 */
@Composable
private fun SkuSelector(
    context: CompareProductContext,
    slot: CompareSlot,
    onSelectVariant: (slot: CompareSlot, productId: String, variantId: String?) -> Unit
) {
    var open by remember(context.productId) { mutableStateOf(false) }

    Box {
        TextButton(
            onClick = { open = true },
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
        ) {
            Text(
                text = context.variantLabel,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = "切换 SKU",
                modifier = Modifier.size(16.dp)
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(CompareProductContext.DEFAULT_VARIANT_LABEL) },
                onClick = {
                    open = false
                    onSelectVariant(slot, context.productId, null)
                }
            )
            context.variants.forEach { variant ->
                DropdownMenuItem(
                    text = { Text(variant.attributesText.ifBlank { "默认规格" }) },
                    onClick = {
                        open = false
                        onSelectVariant(slot, context.productId, variant.id)
                    }
                )
            }
        }
    }
}

/** 模型状态：已解析 / 需要用户选 / 关联失效 / 没有模型。 */
@Composable
private fun ModelStatusLine(
    context: CompareProductContext,
    model: ModelRecord?,
    slot: CompareSlot,
    onChooseModel: (slot: CompareSlot, modelId: String) -> Unit
) {
    when {
        context.missing -> Text(
            text = "商品已删除",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error
        )

        context.requiresModelChoice -> Column {
            Text(
                text = "关联了 ${context.modelCandidates.size} 个模型，请选择用于对比的一个",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ModelCandidateMenu(context, model, slot, onChooseModel)
        }

        context.modelError != null -> Text(
            text = context.modelError,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error
        )

        model != null -> Text(
            text = "3D 模型：${model.displayName}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        else -> Text(
            text = "无 3D 模型 · 仅比较商品信息",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ModelCandidateMenu(
    context: CompareProductContext,
    model: ModelRecord?,
    slot: CompareSlot,
    onChooseModel: (slot: CompareSlot, modelId: String) -> Unit
) {
    var open by remember(context.productId, context.modelCandidates.size) { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
        ) {
            Text(
                text = model?.displayName ?: "选择模型",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = "选择模型",
                modifier = Modifier.size(16.dp)
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            context.modelCandidates.forEach { candidate ->
                DropdownMenuItem(
                    text = { Text(candidate.displayName) },
                    onClick = {
                        open = false
                        onChooseModel(slot, candidate.modelId)
                    }
                )
            }
        }
    }
}

@Composable
private fun ProductAttributeTable(
    a: CompareProductContext?,
    b: CompareProductContext?,
    modifier: Modifier = Modifier
) {
    val rows = buildProductRows(a, b)

    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "项目",
                modifier = Modifier.weight(LABEL_WEIGHT),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "A",
                modifier = Modifier.weight(VALUE_WEIGHT),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.End
            )
            Text(
                text = "B",
                modifier = Modifier.weight(VALUE_WEIGHT),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.End
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        if (rows.isEmpty()) {
            Text(
                text = "两边都还没有可比较的规格信息（在商品详情页添加 SKU 后这里会出现属性对照）。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        } else {
            rows.forEach { row -> AttributeRow(row) }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = "「$NO_DATA」表示该商品没有填写这项信息，不会用默认值补齐。" +
                "主色字段名为标准化参数（已按标准单位对齐），其余按原始字段名对照。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AttributeRow(row: ProductRow) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = row.label,
                modifier = Modifier.weight(LABEL_WEIGHT),
                style = MaterialTheme.typography.labelSmall,
                // 标准参数用主色，原始字段用次级色：一眼能分出哪些行是「对齐过的」
                color = if (row.standard) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = if (row.standard) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            AttributeCell(row.a, row.differs && row.a != NO_DATA)
            AttributeCell(row.b, row.differs && row.b != NO_DATA)
        }
        if (!row.note.isNullOrBlank()) {
            Text(
                text = row.note,
                modifier = Modifier.padding(start = 2.dp, bottom = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
            )
        }
    }
}

@Composable
private fun RowScope.AttributeCell(text: String, highlight: Boolean) {
    val shown = text.ifBlank { NO_DATA }
    Text(
        text = shown,
        modifier = Modifier.weight(VALUE_WEIGHT),
        style = MaterialTheme.typography.bodySmall,
        fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
        color = when {
            highlight -> MaterialTheme.colorScheme.tertiary
            shown == NO_DATA -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.End
    )
}

private const val LABEL_WEIGHT = 1.0f
private const val VALUE_WEIGHT = 1f

/* ------------------------------------------------------------------ */
/* 行数据构建（纯函数，便于 JVM 单测）                                  */
/* ------------------------------------------------------------------ */

internal data class ProductRow(
    val label: String,
    val a: String,
    val b: String,
    /** 两侧不一致：UI 需要做差异标识。 */
    val differs: Boolean,
    /** 是否来自标准参数（而非原始字段名）；UI 用不同颜色区分。 */
    val standard: Boolean = false,
    /** 追溯 / 未标准化 / 冲突说明；null 表示无需额外解释。 */
    val note: String? = null
)

/**
 * 把两个商品压成对照行。
 *
 * 顺序：品牌 / 平台 / 价格 / SKU（商品本体）-> **标准参数行** -> **未映射的原始属性行**。
 *
 * 关键变化（商品参数标准化）：
 *  · 先按**标准参数 ID** 对齐（中底材料 = Midsole = 中底科技 ），再按标准单位比较；
 *  · 已经命中标准参数的原始字段不再重复出原始行，避免同一个值出现两遍；
 *  · 没命中任何别名的原始字段（以及未分类商品）继续按原始名称展示，行为与以前一致；
 *  · 任一侧缺失一律填空字符串，由调用方渲染成 [NO_DATA]，绝不推测。
 */
internal fun buildProductRows(
    a: CompareProductContext?,
    b: CompareProductContext?
): List<ProductRow> {
    val rows = mutableListOf<ProductRow>()

    fun add(label: String, read: (CompareProductContext) -> String?) {
        val aValue = a?.let(read) ?: ""
        val bValue = b?.let(read) ?: ""
        rows += ProductRow(
            label = label,
            a = aValue,
            b = bValue,
            differs = aValue != bValue
        )
    }

    add("品牌") { context -> context.brand?.takeIf { value -> value.isNotBlank() } }
    add("平台") { context -> context.platform.label }
    // 价格缺失就是缺失，不能显示成「¥0.00」
    add("价格") { context ->
        context.priceMinor?.let { CommerceRules.priceText(it, context.currency) }
    }
    add("SKU") { context ->
        context.selectedVariant?.attributesText?.takeIf { text -> text.isNotBlank() }
    }

    val standardPlan = buildStandardRows(a, b)
    rows += standardPlan.rows

    val keys = LinkedHashSet<String>().apply {
        a?.attributes?.keys?.let { addAll(it) }
        b?.attributes?.keys?.let { addAll(it) }
    }
    keys.removeAll(standardPlan.consumedRawNames)
    keys.forEach { key ->
        add(key) { context -> context.attributes[key] }
    }

    return rows
}
