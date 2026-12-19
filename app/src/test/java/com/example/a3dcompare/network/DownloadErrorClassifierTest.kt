package com.example.a3dcompare.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/**
 * 网络异常翻译单测。
 *
 * 重点是「Software caused connection abort」这一类：原文对用户毫无意义，
 * 必须被翻译成可行动的中文提示，并且标记为可重试（下载器会换 HTTP/1.1 再试一次）。
 */
class DownloadErrorClassifierTest {

    @Test
    fun `connection abort is translated and marked retryable`() {
        val description = DownloadErrorClassifier.describe(
            SocketException("Software caused connection abort")
        )

        assertTrue("应提示连接被中断", description.message.contains("连接被中断"))
        assertTrue(
            "应保留原始原因便于排查",
            description.message.contains("Software caused connection abort")
        )
        assertNotNull(description.hint)
        assertTrue("连接中止属于瞬时故障，应允许重试", description.retryable)
    }

    @Test
    fun `port unreachable is matched before generic socket exception`() {
        // PortUnreachableException 是 SocketException 的子类，顺序写错会走到通用分支
        val description = DownloadErrorClassifier.describe(PortUnreachableException("port unreachable"))
        assertTrue(description.message.contains("端口不可达"))
    }

    @Test
    fun `unknown host is not retryable`() {
        val description = DownloadErrorClassifier.describe(UnknownHostException("no-such-host.local"))
        assertTrue(description.message.contains("无法解析域名"))
        assertTrue(description.message.contains("no-such-host.local"))
        assertFalse("域名解析失败重试也没用", description.retryable)
    }

    @Test
    fun `timeout is retryable`() {
        val description = DownloadErrorClassifier.describe(SocketTimeoutException("timeout"))
        assertTrue(description.message.contains("超时"))
        assertTrue(description.retryable)
    }

    @Test
    fun `connection refused is retryable`() {
        val description = DownloadErrorClassifier.describe(ConnectException("Connection refused"))
        assertTrue(description.message.contains("无法建立连接"))
        assertTrue(description.retryable)
    }

    @Test
    fun `tls handshake failure is not retryable`() {
        val description = DownloadErrorClassifier.describe(SSLHandshakeException("bad certificate"))
        assertTrue(description.message.contains("握手失败"))
        assertFalse("证书问题重试无意义", description.retryable)
    }

    @Test
    fun `generic io exception falls back to network error`() {
        val description = DownloadErrorClassifier.describe(IOException("unexpected end of stream"))
        assertTrue(description.message.contains("网络错误"))
        assertTrue(description.retryable)
    }

    @Test
    fun `interrupted io is retryable`() {
        assertTrue(DownloadErrorClassifier.describe(InterruptedIOException("interrupted")).retryable)
    }

    @Test
    fun `non io errors are not retryable and still readable`() {
        val description = DownloadErrorClassifier.describe(IllegalStateException("boom"))
        assertFalse(description.retryable)
        assertTrue(description.message.contains("boom"))
    }
}
