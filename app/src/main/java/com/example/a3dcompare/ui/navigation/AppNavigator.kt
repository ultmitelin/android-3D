package com.example.a3dcompare.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 一级页面。
 *
 * 底部 Tab 只展示 [BOTTOM_TABS] 里的 5 个；[PROFILE] 不再是 Tab，
 * 而是从首页最下方的入口进入的二级页面（仍然是一级目的地，便于返回栈处理）。
 */
enum class AppDestination(val title: String) {
    HOME("首页"),
    COMPARE("对比"),
    LIBRARY("模型库"),
    GENERATE("AI 生成"),
    PRODUCTS("商品"),
    PROFILE("我的");

    companion object {
        /** 底部导航展示的页面，顺序即展示顺序。 */
        val BOTTOM_TABS: List<AppDestination> = listOf(HOME, COMPARE, LIBRARY, GENERATE, PRODUCTS)
    }
}

/**
 * 商品库内部的二级路由。
 *
 * 单独维护一套栈而不是塞进 [AppDestination]：商品详情需要携带 productId，
 * 枚举表达不了参数；同时这样能让「切 Tab 清空返回栈」的既有行为保持不变。
 */
sealed interface ProductRoute {
    /** 商品列表（Tab 的默认落地页） */
    data object List : ProductRoute

    data class Detail(val productId: String) : ProductRoute

    /** [productId] 为 null 表示新增商品 */
    data class Edit(val productId: String?) : ProductRoute
}

/**
 * 商品库发起的「比较这两个商品」请求。
 *
 * 之所以不直接把 ID 塞进 [AppDestination.COMPARE]：一级页面是枚举，带不了参数；
 * 而这份请求只需要被对比页消费一次，用一次性 pending 字段最直接，也不会在返回栈里堆积。
 */
data class CompareLaunch(val productAId: String, val productBId: String)

/**
 * 极简导航器。
 *
 * 项目只有少量平级页面 + 商品库内部三级跳转，没必要引入 navigation-compose
 * （会额外引入导航图、序列化与版本耦合）。这里用显式返回栈保证返回键行为可预测：
 *  · 底部 Tab 切换会清空返回栈（符合 Android 底部导航惯例）；
 *  · 从首页进入「我的」「去对比」这类跳转会入栈，返回键可回到首页；
 *  · 商品库内部（列表 → 详情 → 编辑）有独立返回栈，切走 Tab 时自动复位到列表。
 */
class AppNavigator {

    var current by mutableStateOf(AppDestination.HOME)
        private set

    private val backStack = ArrayDeque<AppDestination>()

    var productRoute by mutableStateOf<ProductRoute>(ProductRoute.List)
        private set

    private val productStack = ArrayDeque<ProductRoute>()

    /** 待对比页消费的商品比较请求；消费后立即置空，避免重复载入。 */
    var pendingCompare by mutableStateOf<CompareLaunch?>(null)
        private set

    val canGoBack: Boolean
        get() = backStack.isNotEmpty() || (current == AppDestination.PRODUCTS && productStack.isNotEmpty())

    fun switchTab(destination: AppDestination) {
        if (destination == current) {
            return
        }
        backStack.clear()
        resetProductRoute()
        current = destination
    }

    fun navigate(destination: AppDestination) {
        if (destination == current) {
            return
        }
        backStack.addLast(current)
        resetProductRoute()
        current = destination
    }

    fun back(): Boolean {
        // 商品库内部优先返回（列表 → 详情 → 编辑 的层级比 Tab 更深）
        if (current == AppDestination.PRODUCTS && productStack.isNotEmpty()) {
            productRoute = productStack.removeLast()
            return true
        }
        val previous = backStack.removeLastOrNull() ?: return false
        current = previous
        return true
    }

    /* ---------------------------- 商品库内部 ---------------------------- */

    fun openProductList() {
        productStack.clear()
        productRoute = ProductRoute.List
    }

    fun openProductDetail(productId: String) {
        pushProductRoute(ProductRoute.Detail(productId))
    }

    /** 编辑商品；[productId] 为 null 表示新增。 */
    fun openProductEditor(productId: String?) {
        pushProductRoute(ProductRoute.Edit(productId))
    }

    private fun pushProductRoute(route: ProductRoute) {
        if (route == productRoute) {
            return
        }
        productStack.addLast(productRoute)
        productRoute = route
    }

    private fun resetProductRoute() {
        productStack.clear()
        productRoute = ProductRoute.List
    }

    /* ------------------------------ 商品比较 ----------------------------- */

    fun requestProductCompare(productAId: String, productBId: String) {
        pendingCompare = CompareLaunch(productAId, productBId)
    }

    fun clearPendingCompare() {
        pendingCompare = null
    }
}
