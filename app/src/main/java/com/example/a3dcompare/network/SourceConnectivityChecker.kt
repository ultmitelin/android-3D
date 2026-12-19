package com.example.a3dcompare.network

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 下载源连通性自检。
 *
 * 存在的意义：当「下载模型」失败时，用户与开发者最需要区分的是
 * 「地址错了」「源挂了」「网络不通」还是「文件本身不是模型」。
 * 这里只取前 512 字节做一个与实际下载完全一致的判定，因此结论是可信的，
 * 不是简单的 ping。
 *
 * 用 `Range: bytes=0-511` 而不是 HEAD：大量静态站（含 GitHub Pages）对某些路径
 * 的 HEAD 处理与 GET 不一致，用真实 GET 才能反映下载时会发生什么。
 */
class SourceConnectivityChecker(
    private val client: OkHttpClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    data class Report(
        val reachable: Boolean,
        val message: String,
        val finalUrl: String = ""
    )

    suspend fun check(rawUrl: String): Report = withContext(dispatcher) {
        val url = RemoteUrl.normalize(rawUrl)
            ?: return@withContext Report(
                reachable = false,
                message = "地址不合法：$rawUrl（需要以 http:// 或 https:// 开头）"
            )

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ModelDownloader.USER_AGENT)
            .header("Accept", "model/gltf-binary,model/gltf+json,application/octet-stream,*/*")
            .header("Range", "bytes=0-511")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val finalUrl = response.request.url.toString()
                if (!response.isSuccessful) {
                    return@withContext Report(
                        reachable = false,
                        message = "HTTP ${response.code}：${statusHint(response.code)}",
                        finalUrl = finalUrl
                    )
                }

                val body = response.body
                    ?: return@withContext Report(false, "服务端响应为空", finalUrl)

                val probe = ByteArray(ModelContentSniffer.PROBE_SIZE)
                var length = 0
                body.byteStream().use { input ->
                    length = input.read(probe, 0, probe.size).coerceAtLeast(0)
                }

                val verdict = ModelContentSniffer.inspect(probe, length)
                when {
                    verdict.looksLikeHtml -> Report(
                        reachable = false,
                        message = "地址可访问，但返回的是网页（HTML）而不是模型文件" +
                            "——通常是路径写错或返回了 404 页面",
                        finalUrl = finalUrl
                    )

                    verdict.looksLikeJson -> Report(
                        reachable = false,
                        message = "地址可访问，但返回的是 JSON 文本。若该地址不是 .gltf 文件，" +
                            "很可能是一个错误响应（例如 {\"error\":\"not found\"}）",
                        finalUrl = finalUrl
                    )

                    verdict.isModel -> Report(
                        reachable = true,
                        message = "可访问，内容是有效的 ${verdict.format?.extension?.uppercase()} 模型",
                        finalUrl = finalUrl
                    )

                    else -> Report(
                        reachable = false,
                        message = "地址可访问，但内容不是 GLB / glTF 模型",
                        finalUrl = finalUrl
                    )
                }
            }
        } catch (error: UnknownHostException) {
            Report(false, "无法解析域名：${error.message}")
        } catch (error: SocketTimeoutException) {
            Report(false, "连接超时：${error.message}")
        } catch (error: IOException) {
            Report(false, "网络错误：${error.message}")
        } catch (error: Exception) {
            Report(false, "检查失败：${error.message}")
        }
    }

    private fun statusHint(code: Int): String = when (code) {
        401, 403 -> "没有访问权限，可能需要登录或已被限制"
        404, 410 -> "路径不存在，请检查 Base URL 与文件路径"
        in 500..599 -> "服务端内部错误"
        else -> "服务端拒绝了请求"
    }
}
