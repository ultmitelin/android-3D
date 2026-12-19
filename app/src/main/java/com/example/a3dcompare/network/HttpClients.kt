package com.example.a3dcompare.network

import com.example.a3dcompare.core.NetworkStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 全局 OkHttp 配置。
 *
 * 3D 模型动辄几十 MB，所以读写超时给得比较宽松；连接超时则保持较短，
 * 让「地址填错 / 后端没开」这类问题快速失败而不是长时间卡住。
 *
 * 说明：当前没有配置日志拦截器——避免把 Authorization 头写进 logcat。
 * 需要调试时请在 debug 变体里显式添加 redactHeader("Authorization") 的拦截器。
 */
object HttpClients {

    fun create(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    /**
     * 仅使用 HTTP/1.1 的备用客户端。
     *
     * 用途：部分网络环境（企业代理、某些移动网络的透明代理、老旧 CDN）
     * 对 HTTP/2 支持不完整，表现正是 `Software caused connection abort`
     * 这类 socket 层中断。用 HTTP/1.1 重试一次往往就能成功，
     * 且不需要用户改任何配置。
     */
    fun createHttp1Fallback(): OkHttpClient = create().newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()
}

/**
 * 下载结果。
 *
 * [Failure.hint] 是给用户看的「下一步该做什么」，与 [Failure.message]（发生了什么）分开：
 * 例如 message 是「HTTP 404」，hint 是「请检查「我的 → 在线示例源」中的地址是否正确」。
 */
sealed interface DownloadResult {

    data class Success(
        val file: File,
        val bytes: Long,
        /** 服务端建议的名字（Content-Disposition 或最终 URL 末段），可能为 null。 */
        val suggestedName: String? = null,
        /** 跟随重定向后的最终地址，排查时非常有用。 */
        val finalUrl: String = ""
    ) : DownloadResult

    data class Failure(
        val message: String,
        val hint: String? = null,
        /** 底层传输瞬时故障（可换协议/重试），区别于 HTTP 4xx/内容不符等确定性失败。 */
        val retryable: Boolean = false
    ) : DownloadResult
}

/**
 * 模型文件下载器。
 *
 * 相比朴素的 copyTo 实现，这里做了五件在网络环境下必需、但容易被忽略的事：
 *
 *  1. **下载前检查网络**：没网时直接给出「设备当前离线」，而不是让用户对着
 *     `Software caused connection abort` 猜是不是服务器坏了。
 *  2. **内容嗅探**：读到前 512 字节就判断这是 GLB / glTF 还是网页。地址写错时
 *     静态站会返回 200 + HTML，不嗅探就会一路走到「魔数不正确」这种无意义的结论。
 *  3. **扩展名由内容决定**：`.glb` 还是 `.gltf` 以实际字节为准，避免服务端
 *     文件名缺失（`download?id=xxx`）时落盘成无法识别的文件。
 *  4. **瞬时故障重试**：socket 层中断先用 HTTP/1.1 客户端重试一次
 *     （见 [HttpClients.createHttp1Fallback]）。
 *  5. **失败可诊断**：错误说明由 [DownloadErrorClassifier] 统一生成，
 *     区分 DNS / 超时 / 连接中断 / TLS / HTTP 状态码。
 */
class ModelDownloader(
    private val client: OkHttpClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** HTTP/1.1 回退客户端；为 null 时不重试。 */
    private val http1FallbackClient: OkHttpClient? = null,
    /** 网络可用性检查；为 null 时跳过预检（便于单元测试）。 */
    private val networkStatus: NetworkStatus? = null
) {

    /**
     * 下载模型到 [targetDir]，并按内容自动补上正确的扩展名。
     *
     * @param baseName 不含扩展名的文件名前缀（例如 `showcase-g01-tripo`）
     * @param onProgress (已下载字节, 总字节)；总字节为 -1 表示未知
     */
    suspend fun downloadModel(
        url: String,
        targetDir: File,
        baseName: String,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): DownloadResult = withContext(dispatcher) {
        networkStatus?.offlineMessage()?.let { offline ->
            return@withContext DownloadResult.Failure(message = offline)
        }

        val normalized = RemoteUrl.normalize(url)
            ?: return@withContext DownloadResult.Failure(
                message = "下载地址不合法：$url",
                hint = "地址需要以 http:// 或 https:// 开头，且不能包含空格等非法字符。"
            )

        val request = try {
            Request.Builder()
                .url(normalized)
                .header("User-Agent", USER_AGENT)
                .header("Accept", ACCEPT)
                .build()
        } catch (error: IllegalArgumentException) {
            return@withContext DownloadResult.Failure(
                message = "下载地址不合法：${error.message}",
                hint = "请检查地址中是否包含未编码的空格或特殊字符。"
            )
        }

        val first = attempt(client, request, targetDir, baseName, onProgress)

        // 只在「瞬时网络故障」时重试，且必须换成 HTTP/1.1 客户端——
        // 用同一个客户端重试大概率会以完全相同的方式再失败一次。
        val fallback = http1FallbackClient
        if (first is DownloadResult.Failure && fallback != null && first.retryable) {
            val second = attempt(fallback, request, targetDir, baseName, onProgress)
            if (second is DownloadResult.Success) {
                return@withContext second
            }
            // 两次都失败：返回第一次的说明（更贴近真实原因），并补一句提示
            return@withContext first.copy(
                hint = listOfNotNull(
                    first.hint,
                    "已用 HTTP/1.1 重试一次仍未成功。"
                ).joinToString(" ")
            )
        }

        first
    }

    /* ------------------------------------------------------------------ */

    private fun attempt(
        httpClient: OkHttpClient,
        request: Request,
        targetDir: File,
        baseName: String,
        onProgress: (Long, Long) -> Unit
    ): DownloadResult {
        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return DownloadResult.Failure(
                        message = "服务返回 HTTP ${response.code} ${response.message}".trim(),
                        hint = hintForStatus(response.code)
                    )
                }

                val body = response.body
                    ?: return DownloadResult.Failure(
                        message = "服务端响应为空",
                        hint = "该地址没有返回任何内容，请确认它指向一个 .glb / .gltf 文件。"
                    )

                val total = body.contentLength()
                val finalUrl = response.request.url.toString()
                targetDir.mkdirs()

                body.byteStream().use { input ->
                    val probe = ByteArray(ModelContentSniffer.PROBE_SIZE)
                    var probeLength = 0
                    while (probeLength < probe.size) {
                        val read = input.read(probe, probeLength, probe.size - probeLength)
                        if (read < 0) break
                        if (read == 0) continue
                        probeLength += read
                    }

                    if (probeLength == 0) {
                        return DownloadResult.Failure(
                            message = "下载内容为空（0 字节）",
                            hint = "服务端返回了空响应：$finalUrl"
                        )
                    }

                    val verdict = ModelContentSniffer.inspect(probe, probeLength)
                    if (!verdict.isModel) {
                        return DownloadResult.Failure(
                            message = if (verdict.looksLikeHtml) {
                                "该地址返回的是网页（HTML），不是模型文件"
                            } else {
                                "该地址的内容不是有效的 GLB / glTF 模型"
                            },
                            hint = "常见原因：路径拼写错误、服务端返回了 404 页面、或需要登录。" +
                                "请检查地址：$finalUrl"
                        )
                    }

                    val extension = verdict.format?.extension ?: "glb"
                    val target = File(targetDir, "$baseName.$extension")
                    if (target.exists()) {
                        target.delete()
                    }

                    var downloaded = 0L
                    try {
                        target.outputStream().use { output ->
                            output.write(probe, 0, probeLength)
                            downloaded += probeLength
                            onProgress(downloaded, if (total > 0) total else -1L)

                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                downloaded += read
                                onProgress(downloaded, if (total > 0) total else -1L)
                            }
                        }
                    } catch (error: Exception) {
                        target.delete()
                        return DownloadResult.Failure(
                            message = "写入文件失败：${error.message}",
                            hint = "请检查设备存储空间是否充足。"
                        )
                    }

                    if (downloaded <= 0L) {
                        target.delete()
                        return DownloadResult.Failure(message = "下载内容为空")
                    }

                    val remoteName = RemoteUrl.fileNameOf(finalUrl)
                    DownloadResult.Success(
                        file = target,
                        bytes = downloaded,
                        suggestedName = remoteName?.takeIf {
                            ModelContentSniffer.extensionOf(it) != null
                        },
                        finalUrl = finalUrl
                    )
                }
            }
        } catch (error: Exception) {
            val description = DownloadErrorClassifier.describe(error)
            DownloadResult.Failure(
                message = description.message,
                hint = description.hint,
                retryable = description.retryable
            )
        }
    }

    private fun hintForStatus(code: Int): String? = when (code) {
        400 -> "请求被拒绝，请检查地址是否正确。"
        401, 403 -> "没有访问权限：该地址可能需要登录或已被限制访问。"
        404, 410 -> "地址不存在：请检查「我的 → 在线示例源」中的 Base URL，以及模型文件路径是否正确。"
        408 -> "服务端等待超时，请稍后重试。"
        429 -> "请求过于频繁，请稍后重试。"
        in 500..599 -> "服务端内部错误，通常需要稍后重试或联系服务提供方。"
        else -> null
    }

    companion object {
        /** 部分 CDN（含 GitHub Pages）会拒绝缺少 UA 的请求。 */
        const val USER_AGENT = "3DCompare/1.0 (Android)"

        private const val ACCEPT =
            "model/gltf-binary,model/gltf+json,application/octet-stream,*/*"

        private const val BUFFER_SIZE = 64 * 1024
    }
}
