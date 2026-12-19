package com.example.a3dcompare.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/**
 * 把底层网络异常翻译成「用户能据此行动」的说明。
 *
 * 为什么单独抽出来：OkHttp / Java 抛出的异常信息对普通用户完全不可读，
 * 例如 `Software caused connection abort`、`Connection refused`、
 * `unexpected end of stream`。而这些恰好是最常见的几类故障，直接回显等于没提示。
 *
 * 纯函数、无 Android 依赖，可直接在 JVM 单测里覆盖。
 */
object DownloadErrorClassifier {

    data class Description(
        val message: String,
        val hint: String?,
        /** 是否属于「可重试」的瞬时故障。 */
        val retryable: Boolean
    )

    fun describe(error: Throwable): Description = when (error) {
        is UnknownHostException -> Description(
            message = "无法解析域名（${error.message?.takeIf { it.isNotBlank() } ?: "unknown host"}）",
            hint = "请检查网络连接，或确认地址中的域名没有拼错。",
            retryable = false
        )

        is SocketTimeoutException -> Description(
            message = "连接超时",
            hint = "网络较慢或服务端无响应，可以稍后重试。",
            retryable = true
        )

        // 注意顺序：PortUnreachableException / NoRouteToHostException / ConnectException
        // 都是 SocketException 的子类，必须先于它匹配，否则会被归入通用「连接被中断」。
        is PortUnreachableException -> Description(
            message = "目标端口不可达（${error.message ?: "port unreachable"}）",
            hint = "目标地址可能未启动服务，或被防火墙拦截。",
            retryable = true
        )

        is NoRouteToHostException -> Description(
            message = "网络不可达（${error.message ?: "no route"}）",
            hint = "当前可能没有可用的互联网连接。",
            retryable = true
        )

        is ConnectException -> Description(
            message = "无法建立连接（${error.message ?: "connection refused"}）",
            hint = "目标地址可能未启动服务，或被防火墙拦截。",
            retryable = true
        )

        // 「连接被中止 / 被重置」：多为链路或代理中断，重试一次通常就能恢复；
        // 部分网络对 HTTP/2 支持不好时也会表现成这样（下载器因此会用 HTTP/1.1 重试一次）。
        is SocketException -> Description(
            message = "连接被中断（${error.message ?: "socket closed"}）",
            hint = "通常是网络切换、代理或服务端主动断开导致的。请确认网络可用后重试；" +
                "若反复出现，可换一个下载源地址。",
            retryable = true
        )

        is SSLHandshakeException -> Description(
            message = "HTTPS 握手失败（${error.message ?: "handshake failed"}）",
            hint = "该地址的证书不受信任。设备时间不正确或使用了自签名证书时会出现此问题。",
            retryable = false
        )

        is SSLException -> Description(
            message = "HTTPS 连接异常（${error.message ?: "ssl error"}）",
            hint = "请确认地址是有效的 https 站点。",
            retryable = false
        )

        is InterruptedIOException -> Description(
            message = "下载被中断",
            hint = null,
            retryable = true
        )

        is IOException -> Description(
            message = "网络错误（${error.message ?: "unknown"}）",
            hint = "请检查网络后重试。",
            retryable = true
        )

        else -> Description(
            message = "下载失败（${error.message ?: error::class.java.simpleName}）",
            hint = null,
            retryable = false
        )
    }
}
