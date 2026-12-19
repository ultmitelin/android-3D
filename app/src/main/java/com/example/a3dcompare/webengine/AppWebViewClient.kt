package com.example.a3dcompare.webengine

import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat

/**
 * WebView 客户端。
 *
 * 职责：
 *  1. 所有本地资源请求交给 [WebViewAssetLoader]（assets + 私有模型目录）；
 *  2. 只允许应用自身的虚拟域名，其它请求一律 403 —— 页面因此无法加载任意外部资源，
 *     也从侧面保证了 JS Bridge 只会被我们自己的页面使用；
 *  3. 外部 http(s) 链接交给系统浏览器，绝不在 WebView 内打开；
 *  4. 渲染进程被杀（多为大模型导致内存压力）时回调宿主，由 UI 层重建 WebView，
 *     而不是让整个 App 一起崩溃。
 */
class AppWebViewClient(
    private val assetLoader: WebViewAssetLoader,
    private val onPageStarted: (String?) -> Unit = {},
    private val onPageFinished: (String?) -> Unit = {},
    private val onRenderGone: (Boolean) -> Unit = {}
) : WebViewClientCompat() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        if (isAppOrigin(uri)) {
            return false
        }
        if (uri.scheme == "http" || uri.scheme == "https") {
            try {
                view.context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (error: Exception) {
                Log.w(TAG, "无法打开外部链接: $uri", error)
            }
        }
        return true
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        if (!isAppOrigin(request.url)) {
            Log.w(TAG, "拦截外部请求: ${request.url}")
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                403,
                "Forbidden",
                emptyMap(),
                null
            )
        }
        return assetLoader.shouldInterceptRequest(request.url)
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
        super.onPageStarted(view, url, favicon)
        onPageStarted(url)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        Log.i(TAG, "页面加载完成: $url")
        onPageFinished(url)
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        Log.e(
            TAG,
            "WebView 渲染进程退出(可能 OOM)，didCrash=${detail.didCrash()}"
        )
        onRenderGone(detail.didCrash())
        // true 表示宿主已处理，避免系统直接杀掉整个应用进程
        return true
    }

    private fun isAppOrigin(uri: Uri): Boolean =
        uri.scheme == "https" && uri.host == WebAssetConfig.DOMAIN

    companion object {
        private const val TAG = "AppWebViewClient"
    }
}
