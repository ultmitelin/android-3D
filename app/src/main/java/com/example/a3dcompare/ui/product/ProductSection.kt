package com.example.a3dcompare.ui.product

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.data.commerce.ProductAssetDraft
import com.example.a3dcompare.data.commerce.ProductAssetType
import com.example.a3dcompare.data.model.ModelRecord
import com.example.a3dcompare.ui.navigation.AppDestination
import com.example.a3dcompare.ui.navigation.AppNavigator
import com.example.a3dcompare.ui.navigation.ProductRoute
import kotlinx.coroutines.launch

/**
 * 商品库入口（底部 Tab「商品」的根 Composable）。
 *
 * 这里集中持有三件事：
 *  1. 一个跨路由共享的 [ProductViewModel]（列表 → 详情 → 编辑 回到列表时搜索条件不丢）；
 *  2. 商品库内部的路由分发（[ProductRoute]）；
 *  3. 图片导入/落库这类「需要文件系统能力」的编排 —— ViewModel 只收草稿，
 *     具体拷贝与清理交给 data 层的 [com.example.a3dcompare.data.commerce.ProductImageStore]。
 */
@Composable
fun ProductSection(
    container: AppContainer,
    navigator: AppNavigator,
    modifier: Modifier = Modifier
) {
    val viewModel: ProductViewModel = viewModel(
        factory = ProductViewModel.factory(container.commerceRepository)
    )
    val state by viewModel.uiState.collectAsState()

    // 两个待比较商品：放在 AppContainer 里，切 Tab 也不会丢
    val compareSelection by container.compareSelection.state.collectAsState()

    // 模型选择器需要全量模型库；模型量级是几十~几百，直接订阅即可
    val models by remember {
        container.modelRepository.observeModels()
    }.collectAsState(initial = emptyList<ModelRecord>())

    val scope = rememberCoroutineScope()
    val imageStore = container.productImageStore

    val route = navigator.productRoute

    // 详情/编辑路由可能在进程重建后直接进入，这里按需补一次 select
    LaunchedEffect(route) {
        val targetId = when (route) {
            is ProductRoute.Detail -> route.productId
            is ProductRoute.Edit -> route.productId
            ProductRoute.List -> null
        }
        if (targetId != null && state.selected?.product?.id != targetId) {
            viewModel.selectProduct(targetId)
        }
        // 进编辑页先清掉列表/详情遗留的旧提示，否则它会挂在保存键上方冒充本次的校验结果
        if (route is ProductRoute.Edit) {
            viewModel.dismissMessage()
        }
    }

    /** 保存成功后应用图片变更：先删（并清理文件）再加，顺序无关但语义清晰。 */
    fun applyImageChanges(
        productId: String,
        newLocalPaths: List<String>,
        removedAssetIds: List<String>,
        existingImages: List<com.example.a3dcompare.data.commerce.ProductAsset>
    ) {
        removedAssetIds.forEach { assetId ->
            val path = existingImages.firstOrNull { it.id == assetId }?.localPath
            viewModel.deleteAsset(assetId)
            if (!path.isNullOrBlank()) {
                scope.launch { imageStore.delete(path) }
            }
        }
        newLocalPaths.forEach { path ->
            viewModel.addAsset(
                productId,
                ProductAssetDraft(
                    assetType = ProductAssetType.MAIN_IMAGE,
                    localPath = path,
                    source = "相册导入"
                )
            )
        }
    }

    when (route) {
        ProductRoute.List -> ProductListScreen(
            state = state,
            compareSelection = compareSelection,
            onQueryChange = viewModel::setQuery,
            onPlatformChange = viewModel::setPlatform,
            onOpenProduct = navigator::openProductDetail,
            onAddProduct = { navigator.openProductEditor(null) },
            onDeleteProduct = { product ->
                // 删除商品时同步清理比较选择，避免对比页拿到失效 ID
                container.compareSelection.remove(product.id)
                viewModel.deleteProduct(product)
            },
            onDismissMessage = viewModel::dismissMessage,
            onOpenModelLibrary = { navigator.switchTab(AppDestination.LIBRARY) },
            onToggleCompare = container.compareSelection::toggle,
            onStartCompare = {
                val selection = container.compareSelection.current
                val productA = selection.a
                val productB = selection.b
                if (productA != null && productB != null) {
                    navigator.requestProductCompare(productA.id, productB.id)
                    navigator.navigate(AppDestination.COMPARE)
                }
            },
            onCancelCompare = container.compareSelection::clear,
            onRemoveFromCompare = container.compareSelection::remove,
            modifier = modifier
        )

        is ProductRoute.Detail -> {
            val detail = state.selected?.takeIf { it.product.id == route.productId }
            if (detail == null) {
                ProductLoadingState(
                    text = if (state.loading) "正在加载商品…" else "商品不存在或已被删除",
                    modifier = modifier
                )
            } else {
                ProductDetailScreen(
                    detail = detail,
                    models = models,
                    busyLabel = state.busyLabel,
                    message = state.message,
                    onBack = { navigator.back() },
                    onEdit = { navigator.openProductEditor(detail.product.id) },
                    onDelete = {
                        // 删除商品时同步清理比较选择，避免对比页拿到失效 ID
                        container.compareSelection.remove(detail.product.id)
                        viewModel.deleteProduct(detail.product) {
                            // 删除后详情必然为空，直接退回列表，避免停在空详情页
                            navigator.back()
                        }
                    },
                    onDismissMessage = viewModel::dismissMessage,
                    onCompareWithOther = {
                        // 把它放进比较选择，然后回列表挑第二个商品
                        container.compareSelection.select(detail.product)
                        navigator.openProductList()
                    },
                    onAddVariant = { draft -> viewModel.addVariant(detail.product.id, draft) },
                    onUpdateVariant = { variantId, draft -> viewModel.updateVariant(variantId, draft) },
                    onDeleteVariant = viewModel::deleteVariant,
                    onLinkModel = { modelId, variantId, isPrimary ->
                        viewModel.linkModel(detail.product.id, modelId, variantId, isPrimary)
                    },
                    onUnlinkModel = { modelId, variantId ->
                        viewModel.unlinkModel(detail.product.id, modelId, variantId)
                    },
                    onSetPrimary = { modelId, variantId ->
                        viewModel.setPrimaryModel(detail.product.id, modelId, variantId)
                    },
                    modifier = modifier
                )
            }
        }

        is ProductRoute.Edit -> {
            val editing = route.productId?.let { id ->
                state.selected?.takeIf { it.product.id == id }
            }
            val waitingForDetail = route.productId != null && editing == null

            if (waitingForDetail) {
                ProductLoadingState(text = "正在加载商品…", modifier = modifier)
            } else {
                ProductEditScreen(
                    initial = editing?.product,
                    existingImages = editing?.assets.orEmpty().filter {
                        it.assetType != ProductAssetType.VIDEO && !it.localPath.isNullOrBlank()
                    },
                    // 已保存的标准参数回填（parameterId -> 用户输入原文）
                    initialParameters = editing?.parameterValues.orEmpty(),
                    saving = state.isBusy,
                    message = state.message,
                    onDismissMessage = viewModel::dismissMessage,
                    onCancel = { pendingImages ->
                        // 取消 = 不保存：本次新拷进来的图片直接清掉，不留孤儿文件
                        pendingImages.forEach { path -> scope.launch { imageStore.delete(path) } }
                        viewModel.dismissMessage()
                        navigator.back()
                    },
                    onSave = { draft, newPaths, removedIds, parameters ->
                        val existingImages = editing?.assets.orEmpty()
                        val productId = route.productId
                        // 保存成功统一回商品库（而不是退回详情），让「已创建 / 已更新」
                        // 提示和列表同时出现在一屏里，不用再二次跳转确认
                        if (productId == null) {
                            viewModel.createProduct(draft, parameters) { product ->
                                applyImageChanges(product.id, newPaths, removedIds, existingImages)
                                navigator.openProductList()
                            }
                        } else {
                            viewModel.updateProduct(productId, draft, parameters) { product ->
                                applyImageChanges(product.id, newPaths, removedIds, existingImages)
                                navigator.openProductList()
                            }
                        }
                    },
                    importImage = { uri -> imageStore.importFromUri(uri) },
                    modifier = modifier
                )
            }
        }
    }
}
