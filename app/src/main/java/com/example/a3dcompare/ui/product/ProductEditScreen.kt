package com.example.a3dcompare.ui.product

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.CommerceRules
import com.example.a3dcompare.data.commerce.Product
import com.example.a3dcompare.data.commerce.catalog.AttributeNormalizer
import com.example.a3dcompare.data.commerce.catalog.CategoryRegistry
import com.example.a3dcompare.data.commerce.catalog.CategorySelection
import com.example.a3dcompare.data.commerce.ProductAsset
import com.example.a3dcompare.data.commerce.ProductDraft
import com.example.a3dcompare.data.commerce.ProductImageStore
import com.example.a3dcompare.ui.components.MessageBanner
import com.example.a3dcompare.ui.components.ScreenHeader
import kotlinx.coroutines.launch

/**
 * 新增 / 编辑商品表单。
 *
 * 图片处理策略（对应「取消编辑不保存」这条要求）：
 *  · 新选的图片先拷进私有目录，但只在**保存成功后**才写入 ProductAsset；
 *  · 取消时把本次新拷的文件删掉，不留孤儿文件；
 *  · 删除已有图片也不立即落库，等保存时一起提交（[removedAssetIds]）。
 *
 * 文本字段的校验在提交时统一跑 [CommerceRules.validate]，与仓库层是同一套规则，
 * 因此不会出现「界面允许但保存失败」的割裂。
 *
 * 标准参数（商品参数标准化）：
 *  · 先选商品类别，再展示该类别下的标准参数输入框；
 *  · 标准参数只是**附加**信息，SKU 原始属性照旧在 SKU 弹窗里维护，两套数据互不覆盖；
 *  · 全部可选：留空就是没有数据，界面不会帮忙填默认值；
 *  · 输入框下方实时预览标准化结果（如 `0.21 kg` -> `210 g`），换算不了就原地提示。
 */
@Composable
fun ProductEditScreen(
    initial: Product?,
    existingImages: List<ProductAsset>,
    saving: Boolean,
    onCancel: (pendingNewImages: List<String>) -> Unit,
    onSave: (
        draft: ProductDraft,
        newImages: List<String>,
        removedAssetIds: List<String>,
        parameters: Map<String, String>
    ) -> Unit,
    importImage: suspend (Uri) -> ProductImageStore.ImportResult,
    modifier: Modifier = Modifier,
    message: String? = null,
    onDismissMessage: () -> Unit = {},
    /** 已保存的标准参数（parameterId -> 原文），用于回填。 */
    initialParameters: Map<String, String> = emptyMap()
) {
    val key = initial?.id ?: "new"

    var title by remember(key) { mutableStateOf(initial?.title.orEmpty()) }
    var brand by remember(key) { mutableStateOf(initial?.brand.orEmpty()) }
    var description by remember(key) { mutableStateOf(initial?.description.orEmpty()) }
    var platform by remember(key) { mutableStateOf(initial?.platform ?: CommercePlatform.MANUAL) }
    var priceInput by remember(key) { mutableStateOf(CommerceRules.priceInputText(initial?.priceMinor)) }
    var currency by remember(key) {
        mutableStateOf(initial?.currency ?: CommerceRules.DEFAULT_CURRENCY)
    }
    var purchaseUrl by remember(key) { mutableStateOf(initial?.purchaseUrl.orEmpty()) }
    var tagsInput by remember(key) { mutableStateOf(initial?.tags.orEmpty().joinToString("，")) }
    var categoryId by remember(key) { mutableStateOf(initial?.category) }
    // 标准参数输入（parameterId -> 原文）。空串表示用户手动清空（保存时清掉该条）。
    var parameterInputs by remember(key) { mutableStateOf<Map<String, String>>(initialParameters) }

    var newImages by remember(key) { mutableStateOf<List<String>>(emptyList()) }
    var removedAssetIds by remember(key) { mutableStateOf<Set<String>>(emptySet()) }

    var localError by remember(key) { mutableStateOf<String?>(null) }
    var importing by remember(key) { mutableStateOf(false) }
    // 提交过一次后才显示字段级红字，避免一进页面就满屏报错
    var submitAttempted by remember(key) { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val keptImages = existingImages.filter { it.id !in removedAssetIds }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                importing = true
                when (val result = importImage(uri)) {
                    is ProductImageStore.ImportResult.Success ->
                        newImages = newImages + result.imported.storedPath

                    is ProductImageStore.ImportResult.Failure -> localError = result.message
                }
                importing = false
            }
        }
    }

    val priceError = CommerceRules.priceInputError(priceInput)
    val titleError = if (title.isBlank() && submitAttempted) "商品标题不能为空" else null
    val urlError = if (purchaseUrl.isNotBlank() && CommerceRules.normalizeUrl(purchaseUrl) == null) {
        "需以 http:// 或 https:// 开头"
    } else {
        null
    }
    // 货币切换后立刻能看到最终展示形态，省得保存回列表才发现符号不对
    val pricePreview = CommerceRules.parsePriceInput(priceInput)
        ?.let { CommerceRules.priceText(it, currency) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ScreenHeader(
                title = if (initial == null) "添加商品" else "编辑商品",
                subtitle = if (initial == null) {
                    "带 * 的为必填；价格、平台等信息可以之后再补，保存后可在详情页添加 SKU"
                } else {
                    "改完点下方「保存」才会写入，点「取消」不会保存任何变更"
                },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = title,
            onValueChange = {
                title = it
                localError = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("商品名称 *") },
            isError = titleError != null,
            supportingText = titleError?.let { { Text(it) } }
        )

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = brand,
            onValueChange = { brand = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("品牌") }
        )

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = description,
            onValueChange = { description = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("商品描述") },
            minLines = 3,
            maxLines = 6
        )

        Spacer(Modifier.height(14.dp))
        SectionLabel("平台")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CommercePlatform.entries.toList(), key = { it.name }) { candidate ->
                FilterChip(
                    selected = platform == candidate,
                    onClick = { platform = candidate },
                    label = { Text(candidate.label) }
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        SectionLabel("价格与货币")
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            OutlinedTextField(
                value = priceInput,
                onValueChange = {
                    priceInput = it
                    localError = null
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("价格") },
                placeholder = { Text("例如 1299.00") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = priceError != null,
                supportingText = priceError?.let { { Text(it) } }
            )
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CommerceRules.supportedCurrencies.sorted(), key = { it }) { code ->
                FilterChip(
                    selected = currency == code,
                    onClick = { currency = code },
                    label = { Text("$code ${CommerceRules.currencySymbol(code).trim()}") }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (pricePreview != null) {
                "列表与详情将显示为 $pricePreview"
            } else {
                "未填价格时，列表与详情显示「价格未知」"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(14.dp))

        OutlinedTextField(
            value = purchaseUrl,
            onValueChange = {
                purchaseUrl = it
                localError = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("商品购买链接") },
            placeholder = { Text("https://…") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            isError = urlError != null,
            supportingText = urlError?.let { { Text(it) } }
        )

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = tagsInput,
            onValueChange = { tagsInput = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("商品标签") },
            placeholder = { Text("用逗号分隔，例如 耳机，降噪") }
        )

        Spacer(Modifier.height(16.dp))
        CategoryAndParameterSection(
            categoryId = categoryId,
            onCategoryChange = { selected ->
                categoryId = selected
                // 换类别后旧标准参数不再属于当前 Schema，但**不删库**：
                // 这里只是不再提交，保存时仓库只写当前类别的参数
            },
            inputs = parameterInputs,
            onInputChange = { parameterId, value ->
                parameterInputs = parameterInputs + (parameterId to value)
            }
        )

        Spacer(Modifier.height(16.dp))
        SkuHintCard()

        Spacer(Modifier.height(16.dp))
        SectionLabel("商品图片")
        Text(
            text = "从系统相册选择，拷贝到应用私有目录；未保存的图片不会保留。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(keptImages, key = { it.id }) { asset ->
                androidx.compose.foundation.layout.Box {
                    LocalProductImage(
                        path = asset.localPath,
                        modifier = Modifier.size(84.dp)
                    )
                    IconButton(
                        onClick = { removedAssetIds = removedAssetIds + asset.id },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "移除这张图片",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
            items(newImages, key = { it }) { path ->
                androidx.compose.foundation.layout.Box {
                    LocalProductImage(path = path, modifier = Modifier.size(84.dp))
                    IconButton(
                        onClick = { newImages = newImages - path },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "移除这张图片",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
            item {
                OutlinedButton(
                    onClick = { imagePicker.launch(pickerRequest()) },
                    enabled = !importing && !saving,
                    modifier = Modifier.size(width = 108.dp, height = 84.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text(
                            text = if (importing) "导入中…" else "选择图片",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }

        if (keptImages.isNotEmpty() || newImages.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "点图片右上角的 ✕ 可移除，保存后生效",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(22.dp))

        // 提示放在保存键正上方：点保存后不需要再滚回页面顶部才能看到原因
        val banner = localError ?: message
        if (banner != null) {
            MessageBanner(
                message = banner,
                onDismiss = {
                    localError = null
                    onDismissMessage()
                },
                isError = localError != null
            )
            Spacer(Modifier.height(10.dp))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { onCancel(newImages) },
                modifier = Modifier.weight(1f),
                enabled = !saving
            ) { Text("取消") }

            Button(
                onClick = {
                    submitAttempted = true
                    val draft = ProductDraft(
                        platform = platform,
                        externalProductId = initial?.externalProductId,
                        title = title,
                        brand = brand,
                        description = description,
                        priceMinor = CommerceRules.parsePriceInput(priceInput),
                        currency = currency,
                        purchaseUrl = purchaseUrl,
                        tags = CommerceRules.parseTags(tagsInput),
                        category = categoryId
                    )
                    // 先跑仓库层同一套规则（标题 / 链接 / 负数价格），再补「12.345」
                    // 这种解析失败但会被当成空价格的格式问题，避免静默丢价
                    val error = CommerceRules.validate(draft)
                        ?: CommerceRules.priceInputError(priceInput)
                    if (error != null) {
                        localError = error
                    } else {
                        localError = null
                        onSave(
                            draft,
                            newImages,
                            removedAssetIds.toList(),
                            currentParameterValues(categoryId, parameterInputs)
                        )
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !saving && !importing
            ) { Text(if (saving) "保存中…" else "保存") }
        }

        Spacer(Modifier.height(24.dp))
    }
}

/**
 * 提交时真正要写的标准参数（纯函数）。
 *
 * 只包含**当前类别**声明过的参数：
 *  · 空串保留在结果里（表示用户清空了该字段，仓库侧会删掉旧值）；
 *  · 其它类别的参数一律不提交，因此换类别不会误删另一套 Schema 下的数据。
 */
internal fun currentParameterValues(
    categoryId: String?,
    inputs: Map<String, String>
): Map<String, String> {
    val category = CategoryRegistry.category(categoryId) ?: return emptyMap()
    return category.attributes
        .mapNotNull { definition -> inputs[definition.id]?.let { definition.id to it.trim() } }
        .toMap()
}

/**
 * 商品类别 + 标准参数编辑区。
 *
 * 设计取舍：
 *  · 类别是**可选**的，不选就是「未分类」，行为与改造前完全一致；
 *  · 标准参数全部可选，不做必填校验——「不填」比「抄一个假值」有意义得多；
 *  · 每个输入框下方实时显示标准化结果，换算失败只提示不阻断（原文仍会保存）。
 */
@Composable
private fun CategoryAndParameterSection(
    categoryId: String?,
    onCategoryChange: (String?) -> Unit,
    inputs: Map<String, String>,
    onInputChange: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionLabel("商品类别（用于参数标准化）")
        Text(
            text = "选择类别后可以按统一口径填写标准参数，对比页会自动按标准单位对齐" +
                "（例如 0.21 kg 与 210 g 会被认成同一个重量）。选「未分类」则保持纯原始字段对比。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CategorySelection.options, key = { it.first ?: "__none__" }) { option ->
                FilterChip(
                    selected = categoryId == option.first,
                    onClick = { onCategoryChange(option.first) },
                    label = { Text(option.second) }
                )
            }
        }

        val category = CategoryRegistry.category(categoryId) ?: return

        Spacer(Modifier.height(10.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f)
            )
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    text = "${category.label}标准参数（全部可选）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "不填就显示「暂无数据」，系统不会推测或补齐。 SKU 的原始规格不受影响。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))

                category.orderedAttributes.forEach { definition ->
                    val raw = inputs[definition.id].orEmpty()
                    val normalized = if (raw.isBlank()) {
                        null
                    } else {
                        AttributeNormalizer.normalize(definition, raw)
                    }
                    val hint = when {
                        normalized == null -> definition.inputHint
                        !normalized.standardized -> "⚠ 未标准化：${normalized.reason}"
                        normalized.display != raw.trim() -> "标准化结果：${normalized.display}"
                        else -> "已识别：${normalized.display}"
                    }
                    OutlinedTextField(
                        value = raw,
                        onValueChange = { onInputChange(definition.id, it) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = {
                            Text(
                                if (definition.hasUnits) {
                                    "${definition.label}（${definition.standardUnit.symbol}）"
                                } else {
                                    definition.label
                                }
                            )
                        },
                        placeholder = { Text(definition.inputHint) },
                        supportingText = {
                            Text(
                                text = hint,
                                color = if (normalized != null && !normalized.standardized) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

/**
 * 「SKU 是什么」的首次使用说明。
 *
 * 表单里不直接编辑 SKU（规格需要逐条维护、还要绑模型，塞进这个长表单会更难用），
 * 但新人看到详情页的「SKU 规格」会一头雾水，所以在保存前先把概念讲清楚。
 */
@Composable
private fun SkuHintCard(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                text = "SKU 是什么？（可选）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "SKU 指同一件商品的不同规格：例如同一款耳机的「黑色」「白色」，" +
                    "或同一台手机的「256G」「512G」，各是一个 SKU。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "这一页填的是整件商品共用的基础信息。保存后到商品详情页的「SKU 规格」里" +
                    "逐条添加规格，就能给每个 SKU 单独绑定一个 3D 模型（比如只给黑色款建了模型）。" +
                    "不添加 SKU 也能正常用：直接用商品级的关联模型做对比即可。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** PickVisualMedia 只需声明图片需求，系统会给出相册选择器（无需存储权限）。 */
private fun pickerRequest() = androidx.activity.result.PickVisualMediaRequest(
    ActivityResultContracts.PickVisualMedia.ImageOnly
)
