package com.example.a3dcompare.webengine

import android.app.Activity
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

/**
 * WebView 的 Chrome 级回调。
 *
 * · 全屏：onShowCustomView / onHideCustomView 把播放器或全屏元素挂到 content 视图上，
 *   并记录状态以便页面退出时正确卸载（避免黑屏残留）。
 * · 文件选择：把 <input type=file> 交给原生 SAF 处理；未注入委托时明确取消回调，
 *   防止 WebView 一直等待而卡死。
 */
class AppWebChromeClient(
    private val activity: Activity,
    private val fileChooserDelegate: FileChooserDelegate? = null
) : WebChromeClient() {

    private var customView: View? = null
    private var customViewCallback: CustomViewCallback? = null

    /**
     * 把页面 JS 的 console 输出转发到 logcat。
     *
     * 3D 引擎跑在 WebView 里，页面内的异常不会出现在 Android 堆栈中；
     * 没有这个转发就只能看到一片黑屏（曾因此排查了很久桥接线程问题）。
     */
    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
        val text = message.message()
        val where = "${message.sourceId()}:${message.lineNumber()}"
        when (message.messageLevel()) {
            ConsoleMessage.MessageLevel.ERROR -> Log.e(TAG, "$text  @$where")
            ConsoleMessage.MessageLevel.WARNING -> Log.w(TAG, "$text  @$where")
            else -> Log.i(TAG, "$text  @$where")
        }
        return true
    }

    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        if (customView != null) {
            // 已有全屏内容，按 WebView 约定直接通知旧回调已隐藏
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        val container = activity.findViewById<ViewGroup>(android.R.id.content)
        container?.addView(
            view,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    override fun onHideCustomView() {
        val view = customView ?: return
        val container = activity.findViewById<ViewGroup>(android.R.id.content)
        container?.removeView(view)
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
    }

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams
    ): Boolean {
        val delegate = fileChooserDelegate
        if (delegate != null) {
            return delegate.onShowFileChooser(webView, filePathCallback, fileChooserParams)
        }
        filePathCallback.onReceiveValue(null)
        return true
    }

    fun destroy() {
        if (customView != null) {
            onHideCustomView()
        }
    }

    companion object {
        private const val TAG = "WebConsole"
    }

    /** SAF 文件选择委托：由 Compose 层用 rememberLauncherForActivityResult 实现。 */
    interface FileChooserDelegate {
        fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams
        ): Boolean
    }
}

/**
 * 把 <input type=file> 请求桥接到 SAF。
 *
 * 用法：Compose 层创建 launcher，把 [launch] 传进来；选择结果通过 [onResult] 回填。
 * 同一时刻只保留一个挂起回调，新请求会先取消旧请求，符合 WebView 的语义。
 */
class WebFileChooserDelegate(
    private val launch: (Array<String>) -> Unit
) : AppWebChromeClient.FileChooserDelegate {

    private var pendingCallback: ValueCallback<Array<Uri>>? = null

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams
    ): Boolean {
        pendingCallback?.onReceiveValue(null)
        pendingCallback = filePathCallback

        val accepted = fileChooserParams.acceptTypes
            ?.filter { it.isNotBlank() }
            ?.toTypedArray()
            ?.takeIf { it.isNotEmpty() }
            ?: arrayOf("*/*")
        launch(accepted)
        return true
    }

    /** 回填选择结果；uris 为 null 表示用户取消。 */
    fun onResult(uris: List<Uri>?) {
        val callback = pendingCallback ?: return
        pendingCallback = null
        callback.onReceiveValue(
            if (uris.isNullOrEmpty()) null else uris.toTypedArray()
        )
    }
}
