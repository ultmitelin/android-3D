package com.example.a3dcompare.ui.product

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.a3dcompare.data.commerce.CommerceRules
import com.example.a3dcompare.data.commerce.ProductAssetType
import com.example.a3dcompare.data.commerce.ProductDetail
import com.example.a3dcompare.data.commerce.catalog.AttributeNormalizer
import com.example.a3dcompare.data.commerce.catalog.CategoryRegistry
import com.example.a3dcompare.data.commerce.ProductModelLink
import com.example.a3dcompare.data.commerce.ProductVariant
import com.example.a3dcompare.data.commerce.ProductVariantDraft
import com.example.a3dcompare.data.commerce.StockStatus
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.ui.components.CompareGlyph
import com.example.a3dcompare.ui.components.EmptyState
import com.example.a3dcompare.ui.components.MessageBanner
import com.example.a3dcompare.ui.components.SourceBadge

/**
 * 标准参数区的副标题：如实报告「已填几项 / 共几项」。
 *
 * 不把没填的项藏起来：详情页也要能看到「哪几项还空着」，
 * 否叫用户根本不知道可以去补。
 */
private fun standardParameterSubtitle(
    product: com.example.a3dcompare.data.commerce.Product,
    detail: ProductDetail
): String {
    val definitions = CategoryRegistry.category(product.category)?.orderedAttributes.orEmpty()
    if (definitions.isEmpty()) {
        return "未分类商品不参与标准参数对比"
    }
    val filled = definitions.count { !detail.parameterValues[it.id].isNullOrBlank() }
    return "已填 $filled / ${definitions.size} 项（点右上角编辑补充）"
}

/**
 * 商品详情：基础信息 + 图片 + SKU + 已关联 3D 模型。
 *
 * 关于「删除商品 / 解除关联不会删模型」：这里所有操作都是 Commerce 侧的，
 * 界面上也明确写清楚模型会保留，避免用户误以为删商品会连带清空模型库。
 */
@Composable
fun ProductDetailScreen(
    detail: ProductDetail,
    models: List<ModelRecord>,
    busyLabel: String?,
    message: String?,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDismissMessage: () -> Unit,
    /** 把本商品加入比较选择，然后回列表挑第二个。 */
    onCompareWithOther: () -> Unit,
    onAddVariant: (ProductVariantDraft) -> Unit,
    onUpdateVariant: (String, ProductVariantDraft) -> Unit,
    onDeleteVariant: (String) -> Unit,
    onLinkModel: (modelId: String, variantId: String?, isPrimary: Boolean) -> Unit,
    onUnlinkModel: (modelId: String, variantId: String?) -> Unit,
    onSetPrimary: (modelId: String, variantId: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val product = detail.product
    val context = LocalContext.current

    var pendingDelete by remember(product.id) { mutableStateOf(false) }
    var skuEditor by remember(product.id) { mutableStateOf<ProductVariant?>(null) }
    var skuEditorOpen by remember(product.id) { mutableStateOf(false) }
    var pendingSkuDelete by remember(product.id) { mutableStateOf<ProductVariant?>(null) }
    var pickerScope by remember(product.id) { mutableStateOf<String?>(null) }
    var pickerOpen by remember(product.id) { mutableStateOf(false) }

    val images = detail.assets.filter {
        it.assetType != ProductAssetType.VIDEO && !it.localPath.isNullOrBlank()
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回商品库"
                    )
                }
                Text(
                    text = "商品详情",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = "编辑商品")
                }
                IconButton(onClick = { pendingDelete = true }) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "删除商品",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        if (busyLabel != null) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }

        if (message != null) {
            item { MessageBanner(message = message, onDismiss = onDismissMessage) }
        }

        /* ------------------------------ 图片 ------------------------------ */
        item {
            if (images.isEmpty()) {
                EmptyState(
                    title = "还没有商品图片",
                    description = "在编辑页从系统相册选图，图片会拷贝到应用私有目录。",
                    actionLabel = "去编辑",
                    onAction = onEdit
                )
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(images, key = { it.id }) { asset ->
                        LocalProductImage(
                            path = asset.localPath,
                            modifier = Modifier.size(width = 160.dp, height = 160.dp),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                        )
                    }
                }
            }
        }

        /* ---------------------------- 进入比较 ---------------------------- */
        item {
            OutlinedButton(
                onClick = onCompareWithOther,
                modifier = Modifier.fillMaxWidth()
            ) {
                CompareGlyph(color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.size(8.dp))
                Text("与其他商品比较")
            }
        }

        /* --------------------------- 基础信息 --------------------------- */
        item {
            ProductSectionCard(title = "基本信息") {
                Text(
                    text = product.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(6.dp))
                ProductMetaLine(product)
                Spacer(Modifier.height(10.dp))
                PriceText(
                    priceMinor = product.priceMinor,
                    currency = product.currency,
                    style = MaterialTheme.typography.headlineSmall
                )
                if (product.tags.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(product.tags, key = { it }) { tag ->
                            AssistChip(onClick = {}, label = { Text(tag) })
                        }
                    }
                }
                if (!product.description.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = product.description!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        /* --------------------------- 购买链接 --------------------------- */
        item {
            ProductSectionCard(title = "购买链接") {
                val url = product.purchaseUrl
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = url ?: "未填写",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (url == null) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        maxLines = 2
                    )
                    if (url != null) {
                        TextButton(
                            onClick = {
                                // 链接在写入前已由 CommerceRules 限定为 http(s)，这里再加一层兜底
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }
                            }
                        ) { Text("打开") }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "平台：${product.platform.label}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "类别：${CategoryRegistry.labelOf(product.category)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        /* --------------------------- 标准参数 --------------------------- */
        item {
            ProductSectionCard(
                title = "标准参数",
                subtitle = standardParameterSubtitle(product, detail)
            ) {
                val definitions = CategoryRegistry.category(product.category)?.orderedAttributes.orEmpty()
                val stored = detail.parameterValues
                if (definitions.isEmpty()) {
                    Text(
                        text = "该商品未选类别（未分类）。在编辑页选「跟鞋」等类别后，" +
                            "可以按统一口径填写单只重量、中底材料等标准参数，对比页会自动对齐。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    definitions.forEach { definition ->
                        val raw = stored[definition.id]
                        val normalized = raw?.let { AttributeNormalizer.normalize(definition, it) }
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Text(
                                text = definition.label,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = normalized?.display ?: "暂无数据",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (normalized == null) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                }
            }
        }

        /* ------------------------------ SKU ------------------------------ */
        item {
            ProductSectionCard(
                title = "SKU 规格",
                subtitle = if (detail.variants.isEmpty()) {
                    "还没有 SKU（可选）"
                } else {
                    "${detail.variants.size} 个 SKU"
                },
                trailing = {
                    TextButton(onClick = {
                        skuEditor = null
                        skuEditorOpen = true
                    }) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(" 添加")
                    }
                }
            ) {
                if (detail.variants.isEmpty()) {
                    Column {
                        Text(
                            text = "SKU = 同一件商品的不同规格，例如同一款耳机的「黑色」「白色」，" +
                                "或同一台手机的「256G」「512G」。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "不是必填项。添加后可以给每个规格单独绑定 3D 模型（比如只给黑色款建了模型）；" +
                                "不添加也没关系，直接用下方商品级的关联模型做对比即可。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        detail.variants.forEach { variant ->
                            VariantRow(
                                variant = variant,
                                currency = product.currency,
                                onEdit = {
                                    skuEditor = variant
                                    skuEditorOpen = true
                                },
                                onDelete = { pendingSkuDelete = variant }
                            )
                        }
                    }
                }
            }
        }

        /* ---------------------------- 关联模型 ---------------------------- */
        item {
            ProductSectionCard(
                title = "关联的 3D 模型",
                subtitle = "从模型库选择，只记录关联关系，不复制模型文件",
                trailing = {
                    TextButton(onClick = {
                        pickerScope = null
                        pickerOpen = true
                    }) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(" 关联")
                    }
                }
            ) {
                if (detail.links.isEmpty()) {
                    Text(
                        text = "还没有关联模型。关联后可以在对比页把商品模型与竞品并排查看。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        detail.links.forEach { link ->
                            val model = detail.models.firstOrNull { it.id == link.modelId }
                            LinkedModelRow(
                                link = link,
                                model = model,
                                variantLabel = detail.variants.firstOrNull { it.id == link.variantId }
                                    ?.attributesText,
                                onSetPrimary = { onSetPrimary(link.modelId, link.variantId) },
                                onUnlink = { onUnlinkModel(link.modelId, link.variantId) }
                            )
                        }
                    }
                }
            }
        }
    }

    /* ------------------------------ 对话框 ------------------------------ */

    if (pendingDelete) {
        AlertDialog(
            onDismissRequest = { pendingDelete = false },
            title = { Text("删除商品") },
            text = {
                Text(
                    "将删除「${product.title}」以及它的 SKU、素材与模型关联记录。\n\n" +
                        "关联的 3D 模型**不会**被删除：" +
                        if (detail.links.isNotEmpty()) {
                            "当前关联了 ${detail.links.size} 个，模型库里的文件会完整保留。"
                        } else {
                            "模型库不受任何影响。"
                        }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = false
                    onDelete()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = false }) { Text("取消") }
            }
        )
    }

    if (skuEditorOpen) {
        SkuEditorDialog(
            initial = skuEditor,
            onDismiss = { skuEditorOpen = false },
            onConfirm = { draft ->
                val editing = skuEditor
                if (editing == null) {
                    onAddVariant(draft)
                } else {
                    onUpdateVariant(editing.id, draft)
                }
                skuEditorOpen = false
            }
        )
    }

    pendingSkuDelete?.let { variant ->
        AlertDialog(
            onDismissRequest = { pendingSkuDelete = null },
            title = { Text("删除 SKU") },
            text = {
                Text(
                    "将删除「${variant.attributesText.ifBlank { "默认规格" }}」，" +
                        "它的专属模型关联会一并解除（模型本身保留），商品级关联不受影响。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteVariant(variant.id)
                    pendingSkuDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingSkuDelete = null }) { Text("取消") }
            }
        )
    }

    if (pickerOpen) {
        ModelPickerDialog(
            models = models,
            variants = detail.variants,
            alreadyLinked = detail.links,
            onDismiss = { pickerOpen = false },
            onConfirm = { modelId, variantId, isPrimary ->
                onLinkModel(modelId, variantId, isPrimary)
                pickerOpen = false
            }
        )
    }
}

/* ---------------------------------------------------------------------- */
/* 行组件                                                                  */
/* ---------------------------------------------------------------------- */

@Composable
private fun VariantRow(
    variant: ProductVariant,
    currency: String,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = variant.attributesText.ifBlank { "默认规格" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StockBadge(variant.stockStatus)
                variant.externalSkuId?.let {
                    Text(
                        text = "SKU：$it",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        PriceText(
            priceMinor = variant.priceMinor,
            currency = currency,
            style = MaterialTheme.typography.bodyMedium
        )
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = "删除 SKU",
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun LinkedModelRow(
    link: ProductModelLink,
    model: ModelRecord?,
    variantLabel: String?,
    onSetPrimary: () -> Unit,
    onUnlink: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (link.isPrimary) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                }
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp)
            ) {
                Text(
                    text = model?.displayName ?: "模型已从模型库删除",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (model != null) {
                        SourceBadge(model.source)
                    }
                    Text(
                        text = if (variantLabel == null) "商品级" else "SKU：$variantLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = onSetPrimary, enabled = !link.isPrimary && model != null) {
                Text(if (link.isPrimary) "主展示模型" else "设为主模型")
            }
            TextButton(onClick = onUnlink) {
                Text("解除关联", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/* ---------------------------------------------------------------------- */
/* SKU 编辑弹窗                                                            */
/* ---------------------------------------------------------------------- */

@Composable
private fun SkuEditorDialog(
    initial: ProductVariant?,
    onDismiss: () -> Unit,
    onConfirm: (ProductVariantDraft) -> Unit
) {
    val draft = initial?.let { ProductVariantDraft.from(it) }
    var attributesInput by remember(initial?.id) {
        mutableStateOf(
            draft?.attributes.orEmpty().entries.joinToString("；") { "${it.key}=${it.value}" }
        )
    }
    var skuInput by remember(initial?.id) { mutableStateOf(draft?.externalSkuId.orEmpty()) }
    var priceInput by remember(initial?.id) {
        mutableStateOf(CommerceRules.priceInputText(draft?.priceMinor))
    }
    var status by remember(initial?.id) { mutableStateOf(draft?.stockStatus ?: StockStatus.IN_STOCK) }
    var error by remember(initial?.id) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加 SKU" else "编辑 SKU") },
        text = {
            Column {
                OutlinedTextField(
                    value = attributesInput,
                    onValueChange = {
                        attributesInput = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("规格") },
                    placeholder = { Text("颜色=曜石黑；尺寸=M") },
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = skuInput,
                    onValueChange = { skuInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("平台 SKU ID（可选）") },
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = priceInput,
                    onValueChange = {
                        priceInput = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("该规格价格（可选）") },
                    placeholder = { Text("留空表示沿用商品价") },
                    singleLine = true,
                    isError = CommerceRules.priceInputError(priceInput) != null,
                    supportingText = CommerceRules.priceInputError(priceInput)?.let { { Text(it) } }
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "库存状态",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(StockStatus.entries.toList(), key = { it.name }) { candidate ->
                        FilterChip(
                            selected = status == candidate,
                            onClick = { status = candidate },
                            label = { Text(candidate.label) }
                        )
                    }
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val candidate = ProductVariantDraft(
                    externalSkuId = skuInput,
                    attributes = com.example.a3dcompare.data.commerce.ProductAttributes
                        .parseUserInput(attributesInput),
                    priceMinor = CommerceRules.parsePriceInput(priceInput),
                    stockStatus = status
                )
                val validation = CommerceRules.validate(candidate)
                    ?: CommerceRules.priceInputError(priceInput)
                if (validation != null) {
                    error = validation
                } else {
                    onConfirm(candidate)
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/* ---------------------------------------------------------------------- */
/* 模型选择弹窗                                                            */
/* ---------------------------------------------------------------------- */

@Composable
private fun ModelPickerDialog(
    models: List<ModelRecord>,
    variants: List<ProductVariant>,
    alreadyLinked: List<ProductModelLink>,
    onDismiss: () -> Unit,
    onConfirm: (modelId: String, variantId: String?, isPrimary: Boolean) -> Unit
) {
    var scope by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }

    val candidates = remember(models, query, scope, alreadyLinked) {
        val linkedIds = alreadyLinked
            .filter { it.variantId == scope }
            .mapTo(HashSet()) { it.modelId }
        models
            .filter { it.id !in linkedIds }
            .filter {
                query.isBlank() ||
                    it.displayName.contains(query, ignoreCase = true) ||
                    it.tags.any { tag -> tag.contains(query, ignoreCase = true) }
            }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从模型库关联") },
        text = {
            Column {
                Text(
                    text = "关联到：",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = scope == null,
                            onClick = { scope = null },
                            label = { Text("商品级") }
                        )
                    }
                    items(variants, key = { it.id }) { variant ->
                        FilterChip(
                            selected = scope == variant.id,
                            onClick = { scope = variant.id },
                            label = { Text(variant.attributesText.ifBlank { "默认规格" }) }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("搜索模型") },
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))

                if (models.isEmpty()) {
                    Text(
                        text = "模型库还没有模型，先去模型库导入 GLB/GLTF。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (candidates.isEmpty()) {
                    Text(
                        text = if (query.isBlank()) "当前层级下的模型都已关联" else "没有匹配的模型",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(modifier = Modifier.height(260.dp)) {
                        items(candidates, key = { it.id }) { model ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onConfirm(model.id, scope, false) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = model.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        SourceBadge(model.source)
                                        Text(
                                            text = model.format.extension.uppercase(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Text(
                                    text = "关联",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
