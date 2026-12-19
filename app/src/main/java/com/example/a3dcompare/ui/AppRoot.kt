package com.example.a3dcompare.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.example.a3dcompare.AppContainer
import com.example.a3dcompare.ui.compare.CompareScreen
import com.example.a3dcompare.ui.components.CompareGlyph
import com.example.a3dcompare.ui.generate.GenerateScreen
import com.example.a3dcompare.ui.home.HomeScreen
import com.example.a3dcompare.ui.library.LibraryScreen
import com.example.a3dcompare.ui.navigation.AppDestination
import com.example.a3dcompare.ui.navigation.AppNavigator
import com.example.a3dcompare.ui.product.ProductSection
import com.example.a3dcompare.ui.profile.ProfileScreen
import com.example.a3dcompare.ui.theme._3DCompareTheme

/**
 * 应用根 Composable：主题 + 底部导航 + 页面分发 + 返回键。
 *
 * 导航结构：
 *  · 底部 5 个 Tab：首页 / 对比 / 模型库 / AI 生成 / 商品；
 *  · 「我的」不再是 Tab，改为首页最下方的入口，进入后隐藏底部栏（属于二级页面）；
 *  · 商品库内部（列表 → 详情 → 编辑）走 [AppNavigator.productRoute]，返回键逐级回退。
 *
 * 主题刻意固定为深色并关闭动态取色：3D 视图需要稳定的中性背景色，
 * 动态取色会让不同设备上的模型呈现效果差异过大。
 */
@Composable
fun AppRoot(container: AppContainer) {
    _3DCompareTheme(darkTheme = true, dynamicColor = false) {
        val navigator = remember { AppNavigator() }
        var compareFullscreen by remember { mutableStateOf(false) }

        // 首次安装：模型库为空时写入两个内置示例，保证开箱即可体验对比
        LaunchedEffect(Unit) {
            container.seedIfNeeded()
        }

        BackHandler(enabled = navigator.canGoBack) {
            navigator.back()
        }

        val hideBottomBar =
            (navigator.current == AppDestination.COMPARE && compareFullscreen) ||
                navigator.current == AppDestination.PROFILE

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            bottomBar = {
                if (!hideBottomBar) {
                    AppBottomBar(
                        current = navigator.current,
                        onSelect = { destination ->
                            compareFullscreen = false
                            navigator.switchTab(destination)
                        }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (navigator.current) {
                    AppDestination.HOME -> HomeScreen(
                        container = container,
                        onOpenCompare = { navigator.navigate(AppDestination.COMPARE) },
                        onOpenLibrary = { navigator.navigate(AppDestination.LIBRARY) },
                        onOpenGenerate = { navigator.navigate(AppDestination.GENERATE) },
                        onOpenProducts = { navigator.switchTab(AppDestination.PRODUCTS) },
                        onOpenProfile = { navigator.navigate(AppDestination.PROFILE) }
                    )

                    AppDestination.COMPARE -> CompareScreen(
                        container = container,
                        pendingCompare = navigator.pendingCompare,
                        onPendingCompareConsumed = navigator::clearPendingCompare,
                        onOpenLibrary = { navigator.navigate(AppDestination.LIBRARY) },
                        onOpenProducts = { navigator.switchTab(AppDestination.PRODUCTS) },
                        onFullscreenChanged = { compareFullscreen = it }
                    )

                    AppDestination.LIBRARY -> LibraryScreen(
                        container = container,
                        onOpenCompare = { navigator.navigate(AppDestination.COMPARE) },
                        onOpenProduct = { productId ->
                            // 从「引用保护弹窗」看商品：先切到商品 Tab，再直接落到详情页
                            navigator.switchTab(AppDestination.PRODUCTS)
                            navigator.openProductDetail(productId)
                        }
                    )

                    AppDestination.GENERATE -> GenerateScreen(
                        container = container,
                        onOpenProfile = { navigator.navigate(AppDestination.PROFILE) },
                        onOpenLibrary = { navigator.navigate(AppDestination.LIBRARY) }
                    )

                    AppDestination.PRODUCTS -> ProductSection(
                        container = container,
                        navigator = navigator
                    )

                    AppDestination.PROFILE -> ProfileScreen(
                        container = container,
                        onBack = { navigator.back() }
                    )
                }
            }
        }
    }
}

@Composable
private fun AppBottomBar(
    current: AppDestination,
    onSelect: (AppDestination) -> Unit
) {
    NavigationBar {
        AppDestination.BOTTOM_TABS.forEach { destination ->
            NavigationBarItem(
                selected = current == destination,
                onClick = { onSelect(destination) },
                icon = {
                    when (destination) {
                        AppDestination.HOME -> Icon(
                            Icons.Filled.Home,
                            contentDescription = destination.title
                        )

                        AppDestination.COMPARE -> CompareGlyph(
                            color = LocalContentColor.current
                        )

                        AppDestination.LIBRARY -> Icon(
                            Icons.Filled.List,
                            contentDescription = destination.title
                        )

                        AppDestination.GENERATE -> Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = destination.title
                        )

                        AppDestination.PRODUCTS -> Icon(
                            Icons.Filled.ShoppingCart,
                            contentDescription = destination.title
                        )

                        // BOTTOM_TABS 不包含 PROFILE，这里只是让 when 完整（未来加回来也不用改）
                        AppDestination.PROFILE -> Icon(
                            Icons.Filled.Person,
                            contentDescription = destination.title
                        )
                    }
                },
                label = { Text(destination.title) }
            )
        }
    }
}
