package com.example.a3dcompare.webengine

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.example.a3dcompare.core.findActivity
import com.example.a3dcompare.webengine.bridge.EngineCommand
import com.example.a3dcompare.webengine.bridge.WebEngineHolder
import androidx.webkit.WebViewAssetLoader

/**
 * 承载 3D 对比引擎的 WebView 容器。
 *
 * 生命周期：
 *  · ON_RESUME -> onResume + resumeTimers
 *  · ON_PAUSE  -> onPause + pauseTimers（暂停 WebGL 与 JS 计时器，降低后台耗电）
 *  · onDispose -> 通知网页释放模型 -> 移除 JS 接口 -> 销毁 WebView
 *
 * 崩溃恢复：
 *  WebView 渲染进程被系统回收时，宿主通过 [crashToken] 变化强制重建一个全新的 WebView，
 *  指令队列仍保留在 [WebEngineHolder] 中，重建后会自动重放（页面就绪时 flush），
 *  因此用户只会看到短暂白屏 + 重新加载，而不是整个 App 闪退。
 */
@Composable
fun CompareWebView(
    engine: WebEngineHolder,
    crashToken: Int,
    fileChooserDelegate: AppWebChromeClient.FileChooserDelegate?,
    modifier: Modifier = Modifier,
    onRenderProcessGone: (Boolean) -> Unit = {},
    onPageReady: () -> Unit = {}
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = activity as? LifecycleOwner
    val assetLoader = remember(context) { WebAssetConfig.create(context) }

    var currentWebView by remember { mutableStateOf<WebView?>(null) }

    // 离开页面：先让网页释放 WebGL 资源，再拆除桥接
    DisposableEffect(engine) {
        onDispose {
            engine.send(EngineCommand.Dispose)
            engine.detach()
        }
    }

    // 前后台切换：暂停 / 恢复渲染
    DisposableEffect(lifecycleOwner, engine) {
        if (lifecycleOwner == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                val webView = currentWebView ?: return@LifecycleEventObserver
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        webView.onResume()
                        webView.resumeTimers()
                    }

                    Lifecycle.Event.ON_PAUSE -> {
                        webView.onPause()
                        webView.pauseTimers()
                    }

                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }

    // 页面内部若有历史记录，返回键先交给网页；单页引擎通常没有历史，直接交给系统
    BackHandler(enabled = currentWebView?.canGoBack() == true) {
        currentWebView?.goBack()
    }

    key(crashToken) {
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { ctx ->
                createEngineWebView(
                    context = ctx,
                    activity = activity,
                    assetLoader = assetLoader,
                    engine = engine,
                    fileChooserDelegate = fileChooserDelegate,
                    onRenderProcessGone = onRenderProcessGone,
                    onPageReady = onPageReady
                ).also { view ->
                    currentWebView = view
                    // 顺序很关键：先 attach（内部会 addJavascriptInterface），再 loadUrl。
                    // addJavascriptInterface 只对之后创建的 JS 上下文生效，
                    // 在 onPageStarted 里注入时页面上下文已存在，接口会静默失效。
                    engine.attach(view)
                    view.loadUrl(WebAssetConfig.ENTRY_URL)
                }
            },
            onRelease = { view ->
                if (currentWebView === view) {
                    currentWebView = null
                }
                destroyWebView(view)
            }
        )
    }
}

/**
 * 创建并配置引擎 WebView。
 *
 * 安全设置（与任务要求一致）：
 *  · 关闭 file:// 与 content:// 访问，页面只通过 https://appassets 取资源；
 *  · 禁止混合内容，避免 https 页面里混入 http 资源；
 *  · 只有在页面属于 [WebAssetConfig.APP_PAGE_PREFIX] 时才注入 JS 接口。
 */
@SuppressLint("SetJavaScriptEnabled")
private fun createEngineWebView(
    context: android.content.Context,
    activity: Activity?,
    assetLoader: WebViewAssetLoader,
    engine: WebEngineHolder,
    fileChooserDelegate: AppWebChromeClient.FileChooserDelegate?,
    onRenderProcessGone: (Boolean) -> Unit,
    onPageReady: () -> Unit
): WebView {
    return WebView(context).apply {
        setLayerType(View.LAYER_TYPE_HARDWARE, null)

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true

            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false

            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            // 3D 手势交给页面自己处理
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)

            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        // 调试包允许 Chrome DevTools 检查，正式包关闭
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        webViewClient = AppWebViewClient(
            assetLoader = assetLoader,
            onPageStarted = { url ->
                engine.onPageStarted()
                engine.syncJavascriptInterface(url)
            },
            onPageFinished = { url ->
                engine.syncJavascriptInterface(url)
                engine.onPageFinished()
                onPageReady()
            },
            onRenderGone = { didCrash -> onRenderProcessGone(didCrash) }
        )

        if (activity != null) {
            webChromeClient = AppWebChromeClient(activity, fileChooserDelegate)
        }
        // 注意：不在这里 loadUrl。页面加载由调用方在 attach() 之后触发。
    }
}

private fun destroyWebView(webView: WebView) {
    try {
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.removeJavascriptInterface(WebEngineHolder.JS_INTERFACE)
        webView.webChromeClient = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    } catch (error: Exception) {
        android.util.Log.w("CompareWebView", "销毁 WebView 失败", error)
    }
}
