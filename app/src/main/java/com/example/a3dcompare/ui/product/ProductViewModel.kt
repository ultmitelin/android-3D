package com.example.a3dcompare.ui.product

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.CommerceRepository
import com.example.a3dcompare.data.commerce.CommerceResult
import com.example.a3dcompare.data.commerce.Product
import com.example.a3dcompare.data.commerce.ProductAssetDraft
import com.example.a3dcompare.data.commerce.ProductDetail
import com.example.a3dcompare.data.commerce.ProductDraft
import com.example.a3dcompare.data.commerce.ProductModelLink
import com.example.a3dcompare.data.commerce.ProductVariantDraft
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 商品页 UI 状态。
 *
 * 单一 StateFlow 下行，与模型库 / 对比页保持一致：UI 只消费 [ProductUiState]，
 * 不订阅多个分散的 Flow，避免出现「列表已更新但详情还是旧的」这种撕裂状态。
 */
data class ProductUiState(
    /** 列表 / 搜索结果（由 SQL 过滤后回推） */
    val products: List<Product> = emptyList(),
    /** 商品 ID -> 本地主图路径（列表缩略图用，只含已导入本地的图片） */
    val images: Map<String, String> = emptyMap(),
    val query: String = "",
    /** null 表示全部平台 */
    val platform: CommercePlatform? = null,
    /** 当前选中的商品详情（含 SKU / 素材 / 关联模型） */
    val selected: ProductDetail? = null,
    val loading: Boolean = true,
    /** 正在进行的操作描述，例如「正在创建商品…」 */
    val busyLabel: String? = null,
    /** 一次性提示（成功 / 失败都可读），展示后由 UI 调用 dismissMessage */
    val message: String? = null
) {
    val isEmpty: Boolean get() = products.isEmpty() && !loading

    val isBusy: Boolean get() = busyLabel != null

    /** 详情面板是否有可展示的关联模型。 */
    val hasLinkedModels: Boolean get() = selected?.models?.isNotEmpty() == true

    /** 列表卡片用的主图路径。 */
    fun imageOf(productId: String): String? = images[productId]
}

/**
 * 商品业务 ViewModel。
 *
 * 职责边界：
 *  · 只依赖 [CommerceRepository]，不碰 Room / 文件系统；
 *  · 搜索与平台筛选下推到 SQL（与模型库同样的 debounce + flatMapLatest 策略）；
 *  · 删除商品只删商品侧数据，不会删除模型——所以这里没有任何「同时删模型」的分支。
 *
 * 说明：本项目没有 UseCase 分层（其余 ViewModel 都直接依赖 Repository），
 * 这里保持一致，不额外造一层空壳。
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class ProductViewModel(
    private val repository: CommerceRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProductUiState())
    val uiState: StateFlow<ProductUiState> = _uiState.asStateFlow()

    private val query = MutableStateFlow("")
    private val platform = MutableStateFlow<CommercePlatform?>(null)
    private val selectedId = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            combine(
                combine(query.debounce(180), platform) { q, p -> q to p }
                    .flatMapLatest { (q, p) -> repository.observeProducts(q, p) },
                repository.observePrimaryImagePaths()
            ) { products, images ->
                // 只保留当前列表里出现过的主图，避免 map 随商品增长无限膨胀
                val visibleIds = products.mapTo(HashSet()) { it.id }
                products to images.filterKeys { it in visibleIds }
            }.collect { (products, images) ->
                _uiState.update { it.copy(products = products, images = images, loading = false) }
            }
        }

        viewModelScope.launch {
            selectedId
                .flatMapLatest { id ->
                    if (id == null) flowOf<ProductDetail?>(null) else repository.observeProductDetail(id)
                }
                .collect { detail ->
                    // 商品被删除后详情自然会变成 null，列表侧由 SQL Flow 同步刷新
                    _uiState.update { it.copy(selected = detail) }
                }
        }
    }

    /* ------------------------------ 筛选 ------------------------------ */

    fun setQuery(value: String) {
        query.value = value
        _uiState.update { it.copy(query = value) }
    }

    fun setPlatform(value: CommercePlatform?) {
        platform.value = value
        _uiState.update { it.copy(platform = value) }
    }

    fun selectProduct(productId: String) {
        selectedId.value = productId
    }

    fun clearSelection() {
        selectedId.value = null
    }

    /* ------------------------------ 增删改 ----------------------------- */

    /**
     * 新建商品。
     *
     * [onSuccess] 用于「保存后返回上一页」这类导航副作用：由 UI 决定跳哪里，
     * ViewModel 不持有导航器（与其它 ViewModel 一致）。
     */
    /**
     * 新建商品。
     *
     * [parameters] 是用户在编辑页填的标准参数（parameterId -> 原文）。它**不**属于
     * [ProductDraft]：标准参数是另一张表，商品本体保存成功后再单独同步，
     * 这样即使参数写入失败也不会把整个商品回滚。
     */
    fun createProduct(
        draft: ProductDraft,
        parameters: Map<String, String> = emptyMap(),
        onSuccess: ((Product) -> Unit)? = null
    ) {
        val completion: (Product) -> Unit = { product ->
            // 新建后自动选中，方便继续挂 SKU / 关联模型
            selectedId.value = product.id
            onSuccess?.invoke(product)
        }
        var parameterWarning: String? = null
        launchAction("正在创建商品…", onSuccess = { product ->
            completion(product)
            withParameterWarning("已创建「${product.title}」", parameterWarning)
        }) {
            val created = repository.createProduct(draft)
            if (created is CommerceResult.Success) {
                parameterWarning = syncParameters(created.value.id, parameters)
            }
            created
        }
    }

    fun updateProduct(
        productId: String,
        draft: ProductDraft,
        parameters: Map<String, String> = emptyMap(),
        onSuccess: ((Product) -> Unit)? = null
    ) {
        var parameterWarning: String? = null
        launchAction("正在保存…", onSuccess = { product ->
            onSuccess?.invoke(product)
            withParameterWarning("已更新「${product.title}」", parameterWarning)
        }) {
            val updated = repository.updateProduct(productId, draft)
            if (updated is CommerceResult.Success) {
                parameterWarning = syncParameters(productId, parameters)
            }
            updated
        }
    }

    /**
     * 商品本体与标准参数分两步写：本体成功但参数写失败时，
     * 提示里必须如实说出来，不能假装全部成功。
     */
    private fun withParameterWarning(base: String, warning: String?): String =
        if (warning.isNullOrBlank()) base else "$base（但$warning）"

    /**
     * 把编辑页的标准参数同步进库（只动差异项，不碰原始属性与其它类别）。
     *
     * 规则：空串 = 用户手动清空 -> 删除该条；与已存原文一致 -> 不写库（避免无意义 updatedAt 跳动）。
     *
     * @return null 表示全部成功；否则是可直接展示的失败描述（**绝不静默吞掉**）。
     */
    private suspend fun syncParameters(productId: String, values: Map<String, String>): String? {
        if (values.isEmpty()) {
            return null
        }
        val existing = repository.listProductParameters(productId).associateBy { it.parameterId }
        val failures = mutableListOf<String>()
        values.forEach { (parameterId, rawValue) ->
            val trimmed = rawValue.trim()
            val current = existing[parameterId]
            when {
                trimmed.isEmpty() -> if (current != null) {
                    if (!repository.clearProductParameter(productId, parameterId)) {
                        failures += parameterId
                    }
                }

                current?.rawValue == trimmed -> Unit
                else -> {
                    val result = repository.setProductParameter(productId, parameterId, trimmed)
                    if (result is CommerceResult.Failure) {
                        failures += "$parameterId（${result.message}）"
                    }
                }
            }
        }
        return if (failures.isEmpty()) null else "部分标准参数未保存：${failures.joinToString("；")}"
    }

    fun deleteProduct(product: Product, onDeleted: (() -> Unit)? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyLabel = "正在删除…", message = null) }
            val deleted = repository.deleteProduct(product.id)
            if (deleted) {
                if (selectedId.value == product.id) {
                    selectedId.value = null
                }
                onDeleted?.invoke()
            }
            _uiState.update {
                it.copy(
                    busyLabel = null,
                    message = if (deleted) {
                        // 刻意提示「模型保留」，这是本设计最重要的行为约定
                        "已删除「${product.title}」，关联模型的记录与文件保持不变"
                    } else {
                        "删除失败：数据库写入异常，商品已保留"
                    }
                )
            }
        }
    }

    /* ------------------------------- SKU ------------------------------ */

    fun addVariant(productId: String, draft: ProductVariantDraft) {
        launchAction("正在添加 SKU…", onSuccess = { "已添加 SKU：${it.attributesText}" }) {
            repository.addVariant(productId, draft)
        }
    }

    fun updateVariant(variantId: String, draft: ProductVariantDraft) {
        launchAction("正在保存 SKU…", onSuccess = { "SKU 已更新" }) {
            repository.updateVariant(variantId, draft)
        }
    }

    fun deleteVariant(variantId: String) {
        viewModelScope.launch {
            val deleted = repository.deleteVariant(variantId)
            _uiState.update {
                it.copy(message = if (deleted) "已删除该 SKU" else "删除 SKU 失败")
            }
        }
    }

    /* ------------------------------- 素材 ----------------------------- */

    fun addAsset(productId: String, draft: ProductAssetDraft) {
        launchAction("正在添加素材…", onSuccess = { "已添加素材：${it.assetType.label}" }) {
            repository.addAsset(productId, draft)
        }
    }

    fun deleteAsset(assetId: String) {
        viewModelScope.launch {
            val deleted = repository.deleteAsset(assetId)
            _uiState.update {
                it.copy(message = if (deleted) "已删除素材" else "删除素材失败")
            }
        }
    }

    /* ---------------------------- 商品↔模型 ---------------------------- */

    /**
     * 关联已有模型（不复制、不移动模型文件，只写一条关联行）。
     *
     * @param isPrimary 设为 true 时该商品其它关联会自动降级为主模型之外的普通关联
     */
    fun linkModel(
        productId: String,
        modelId: String,
        variantId: String? = null,
        isPrimary: Boolean = false
    ) {
        launchAction<ProductModelLink>("正在关联模型…", onSuccess = { "模型已关联到商品" }) {
            repository.linkModel(productId, modelId, variantId, isPrimary)
        }
    }

    fun unlinkModel(productId: String, modelId: String, variantId: String? = null) {
        viewModelScope.launch {
            val removed = repository.unlinkModel(productId, modelId, variantId)
            _uiState.update {
                it.copy(
                    message = if (removed) {
                        "已解除关联，模型本身仍然保留在模型库"
                    } else {
                        "没有找到该关联"
                    }
                )
            }
        }
    }

    /** 把已有关联设为主展示模型（其余自动降级）。 */
    fun setPrimaryModel(productId: String, modelId: String, variantId: String? = null) {
        viewModelScope.launch {
            val updated = repository.setPrimaryModel(productId, modelId, variantId)
            _uiState.update {
                it.copy(
                    message = if (updated) {
                        "已设为主展示模型"
                    } else {
                        "设置失败：该模型尚未关联到这件商品"
                    }
                )
            }
        }
    }

    /* ------------------------------------------------------------------ */

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun <T> launchAction(
        busyLabel: String?,
        onSuccess: (T) -> String,
        action: suspend () -> CommerceResult<T>
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyLabel = busyLabel, message = null) }
            val result = action()
            _uiState.update { state ->
                when (result) {
                    is CommerceResult.Success -> state.copy(busyLabel = null, message = onSuccess(result.value))
                    is CommerceResult.Failure -> state.copy(busyLabel = null, message = result.message)
                }
            }
        }
    }

    companion object {
        fun factory(repository: CommerceRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { ProductViewModel(repository) }
        }
    }
}
