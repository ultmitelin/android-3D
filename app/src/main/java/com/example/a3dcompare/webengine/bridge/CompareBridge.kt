package com.example.a3dcompare.webengine.bridge

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * JS -> Kotlin 的桥接对象。
 *
 * 安全约束（对应任务要求的「不允许任意外部网页调用原生接口」）：
 *  1. 该对象只会注入到本应用虚拟域名 (https://appassets.androidplatform.net) 的页面，
 *     且由 [WebEngineHolder] 在页面开始加载时按 URL 判断后注入 / 移除；
 *  2. 每次回调都再次校验「当前页面 URL」是否仍属于允许的前缀，
 *     防止页面内被注入的 iframe 或重定向后继续调用；
 *  3. 只接受符合协议的 JSON 报文，未知/畸形报文转换为协议错误事件，不执行任何原文。
 *
 * ⚠ 线程模型（这是一个曾经真实踩过的坑，务必保持）：
 *   [postMessage] 由 WebView 在 **JavaBridge 线程** 上回调，不是主线程。
 *   而 WebView 的所有方法（包括 getUrl()）**只能在创建它的线程（主线程）调用**，
 *   在桥接线程里碰 WebView 会抛 "A WebView method was called on thread 'JavaBridge'"，
 *   导致 JS 侧每个事件都收到 "Java exception was raised during method invocation"，
 *   表现为页面卡在「引擎初始化中」且模型加载状态永不更新。
 *   因此这里**不持有 WebView**，只读主线程写入的 URL 快照。
 */
class CompareBridge(
    private val allowedUrlPrefix: String,
    private val onEvent: (EngineEvent) -> Unit,
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
) {

    /** 当前页面 URL 的快照；由主线程在 onPageStarted / onPageFinished 时写入。 */
    @Volatile
    private var currentUrl: String? = null

    /** 仅供主线程调用。 */
    fun updateCurrentUrl(url: String?) {
        currentUrl = url
    }

    @JavascriptInterface
    fun postMessage(raw: String?) {
        // 任何异常都不能抛回 JS：否则页面侧会把整条通信链路当成坏的。
        val event = try {
            if (raw.isNullOrBlank()) {
                EngineEvent.ProtocolError("EMPTY_MESSAGE", "收到空报文")
            } else if (!isTrustedCaller()) {
                Log.w(TAG, "拒绝来自非受信页面的桥接调用")
                EngineEvent.ProtocolError("UNTRUSTED_ORIGIN", "调用方页面不在受信白名单内")
            } else {
                BridgeCodec.decode(raw)
            }
        } catch (error: Throwable) {
            Log.e(TAG, "处理桥接报文失败", error)
            EngineEvent.ProtocolError("BRIDGE_FAILED", error.message ?: "桥接内部错误")
        }

        // 事件最终会驱动 Compose 状态，统一切回主线程，避免跨线程更新 UI 状态。
        mainHandler.post { onEvent(event) }
    }

    /** 只读快照，不触碰任何 WebView API。 */
    private fun isTrustedCaller(): Boolean = currentUrl?.startsWith(allowedUrlPrefix) == true

    companion object {
        private const val TAG = "CompareBridge"
    }
}

/**
 * Kotlin -> JS 的指令通道 + 指令队列。
 *
 * 为什么需要队列：
 *   WebView 的 JS 环境在 onPageFinished 之前可能尚未初始化完成，此时 evaluateJavascript
 *   会被丢弃。因此页面就绪前的指令先入队，页面加载完成后再按顺序补发，
 *   避免「进页面后第一次选择模型无反应」这类时序问题。
 */
class WebEngineHolder(
    private val allowedUrlPrefix: String,
    private val maxQueuedCommands: Int = 32
) {

    private var webView: WebView? = null
    private var pageReady = false
    private val pending = ArrayDeque<EngineCommand>()

    var onEvent: ((EngineEvent) -> Unit)? = null

    val bridge: CompareBridge = CompareBridge(
        allowedUrlPrefix = allowedUrlPrefix,
        onEvent = { event -> onEvent?.invoke(event) }
    )

    /**
     * 绑定 WebView 并注入 JS 接口。
     *
     * ⚠ 调用时序：**必须在 loadUrl() 之前调用**。
     *   addJavascriptInterface 只对「之后创建的 JS 上下文」生效；
     *   等 onPageStarted 再注入时页面上下文已存在，接口不会出现在 window 上，
     *   表现为 JS 侧 AppBridge === undefined、页面一条事件也发不出来。
     *
     * 线程约束：必须在主线程调用（WebView 要求）。
     */
    fun attach(view: WebView) {
        webView = view
        pageReady = false
        bridge.updateCurrentUrl(null)
        view.addJavascriptInterface(bridge, JS_INTERFACE)
    }

    fun onPageStarted() {
        pageReady = false
    }

    fun onPageFinished() {
        pageReady = true
        flushPending()
        // 主动探测一次，便于在日志/UI 中确认引擎存活
        dispatch(EngineCommand.Ping("page-finished"))
        probeBridge()
    }

    /**
     * 桥接自检：把页面上 AppHost / AppBridge 的存在情况打到 logcat。
     *
     * 排查「页面已加载但 Kotlin 收不到任何事件」这类问题时，
     * 这一步能直接区分到底是 JS 侧没跑，还是接口没注入。
     */
    private fun probeBridge() {
        val view = webView ?: return
        val script = "(function(){try{" +
            "return 'AppHost='+(typeof window.AppHost)+'/AppBridge='+(typeof window.AppBridge);" +
            "}catch(e){return 'PROBE_ERROR:'+e;}})()"
        try {
            view.evaluateJavascript(script) { result -> Log.i(TAG, "桥接自检: $result") }
        } catch (error: Exception) {
            Log.e(TAG, "桥接自检失败", error)
        }
    }

    /** 线程约束：必须在主线程调用（Compose LaunchedEffect / WebView 回调均在主线程）。 */
    fun send(command: EngineCommand) {
        if (pageReady) {
            dispatch(command)
        } else {
            if (pending.size >= maxQueuedCommands) {
                pending.removeFirst()
                Log.w(TAG, "指令队列已满，丢弃最早的一条指令")
            }
            pending.addLast(command)
        }
    }

    fun detach() {
        pageReady = false
        pending.clear()
        bridge.updateCurrentUrl(null)
        webView?.removeJavascriptInterface(JS_INTERFACE)
        webView = null
    }

    /**
     * 仅当页面属于受信前缀时才注入 JS 接口。
     *
     * 线程约束：**必须**在主线程调用（WebView 的回调、addJavascriptInterface 均要求主线程）。
     * 同时把当前 URL 快照交给 [bridge]——桥接线程不能读 WebView。
     */
    fun syncJavascriptInterface(url: String?) {
        bridge.updateCurrentUrl(url)

        val view = webView ?: return
        if (url != null && url.startsWith(allowedUrlPrefix)) {
            view.addJavascriptInterface(bridge, JS_INTERFACE)
        } else {
            view.removeJavascriptInterface(JS_INTERFACE)
        }
    }

    private fun flushPending() {
        if (pending.isEmpty()) {
            return
        }
        val queued = pending.toList()
        pending.clear()
        queued.forEach(::dispatch)
    }

    private fun dispatch(command: EngineCommand) {
        val view = webView ?: return
        if (!pageReady) {
            pending.addLast(command)
            return
        }
        val json = BridgeCodec.encode(command)
        val script = "window.AppHost && window.AppHost.receive(${JSONObject.quote(json)});"
        try {
            view.evaluateJavascript(script, null)
        } catch (error: Exception) {
            Log.e(TAG, "下发指令失败: ${command::class.simpleName}", error)
        }
    }

    companion object {
        private const val TAG = "WebEngineHolder"
        const val JS_INTERFACE = "AppBridge"
    }
}
