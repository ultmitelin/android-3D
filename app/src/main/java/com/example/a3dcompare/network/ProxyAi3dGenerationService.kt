package com.example.a3dcompare.network

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * 基于 OkHttp 的「后端代理」实现。
 *
 * 协议契约（详见仓库根目录 AI_PROXY.md）：
 *
 *   POST {baseUrl}/v1/3d/generations
 *     Header: Authorization: Bearer <token>
 *     Body:   { "prompt": "...", "format": "glb", "model": "可选，模型名" }
 *     200:    { "taskId": "abc123" }
 *
 *   GET  {baseUrl}/v1/3d/generations/{taskId}
 *     200:    {
 *               "status": "queued" | "running" | "succeeded" | "failed",
 *               "progress": 0.42,
 *               "modelUrl": "https://.../model.glb",
 *               "name": "可选，建议文件名",
 *               "error": "仅 failed 时出现"
 *             }
 *
 * 这里刻意只用 OkHttp + org.json，不引入 Retrofit/Moshi 的额外代码生成依赖：
 * 网络层足够薄，替换第三方服务时改动面很小，同时保持可读性。
 */
class ProxyAi3dGenerationService(
    private val configProvider: () -> AiServiceConfig,
    private val client: OkHttpClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) : Ai3dGenerationService {

    override val isConfigured: Boolean
        get() = configProvider().isConfigured

    override val providerLabel: String = "后端代理"

    override fun configurationHint(): String =
        "请配置后端代理地址与访问令牌；密钥只应保存在服务端。"

    override suspend fun submit(request: AiGenerationRequest): Result<AiGenerationTicket> =
        withContext(dispatcher) {
            val config = configProvider()
            if (!config.isConfigured) {
                return@withContext Result.failure(
                    AiServiceException.ConfigurationRequired("AI 服务未配置，请先填写后端地址与令牌")
                )
            }
            if (request.prompt.isBlank()) {
                return@withContext Result.failure(
                    AiServiceException.Protocol("提示词不能为空")
                )
            }

            val body = JSONObject().apply {
                put("prompt", request.prompt)
                put("format", request.format)
                if (config.modelHint.isNotBlank()) {
                    put("model", config.modelHint)
                }
            }

            execute(
                method = "POST",
                url = config.normalizedBaseUrl + "/v1/3d/generations",
                token = config.apiKey,
                jsonBody = body
            ).fold(
                onSuccess = { json ->
                    val taskId = json.optString("taskId").trim()
                    if (taskId.isEmpty()) {
                        Result.failure(
                            AiServiceException.Protocol("服务端未返回 taskId")
                        )
                    } else {
                        Result.success(AiGenerationTicket(taskId))
                    }
                },
                onFailure = { error -> Result.failure(error) }
            )
        }

    override suspend fun poll(ticket: AiGenerationTicket): Result<AiTaskState> =
        withContext(dispatcher) {
            val config = configProvider()
            if (!config.isConfigured) {
                return@withContext Result.failure(
                    AiServiceException.ConfigurationRequired("AI 服务未配置，请先填写后端地址与令牌")
                )
            }

            execute(
                method = "GET",
                url = config.normalizedBaseUrl + "/v1/3d/generations/" + ticket.taskId,
                token = config.apiKey,
                jsonBody = null
            ).fold(
                onSuccess = { json -> Result.success(parseState(json)) },
                onFailure = { error -> Result.failure(error) }
            )
        }

    override suspend fun submitImage(request: AiGenerationRequest): Result<AiGenerationTicket> =
        withContext(dispatcher) {
            val config = configProvider()
            if (!config.isConfigured) {
                return@withContext Result.failure(
                    AiServiceException.ConfigurationRequired("AI 服务未配置，请先填写后端地址与令牌")
                )
            }
            val bytes = request.imageBytes
            if (bytes == null || bytes.isEmpty()) {
                return@withContext Result.failure(
                    AiServiceException.Protocol("没有选择图片")
                )
            }
            if (bytes.size > MAX_IMAGE_BYTES) {
                return@withContext Result.failure(
                    AiServiceException.Protocol(
                        "图片过大（${bytes.size / 1024 / 1024.0f}MB），上限 8MB"
                    )
                )
            }

            val mime = request.imageMime?.takeIf { it.isNotBlank() } ?: "image/png"
            val fileName = request.imageName?.takeIf { it.isNotBlank() } ?: "upload.png"
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    fileName,
                    bytes.toRequestBody(mime.toMediaType())
                )
                .addFormDataPart("prompt", request.prompt.trim())
                .apply {
                    if (config.modelHint.isNotBlank()) {
                        addFormDataPart("model", config.modelHint)
                    }
                }
                .build()

            val requestBuilder = try {
                Request.Builder()
                    .url(config.normalizedBaseUrl + "/v1/3d/generations/image")
                    .header("Authorization", "Bearer ${config.apiKey}")
                    .header("Accept", "application/json")
                    .post(body)
            } catch (error: IllegalArgumentException) {
                return@withContext Result.failure(
                    AiServiceException.Protocol("后端地址不合法：${error.message}")
                )
            }

            readTicket(requestBuilder.build())
        }

    /* ------------------------------------------------------------------ */

    private fun parseState(json: JSONObject): AiTaskState {
        val status = json.optString("status").lowercase()
        return when (status) {
            "queued", "pending" -> AiTaskState.Queued
            "running", "processing", "in_progress" -> {
                val raw = json.optDouble("progress", Double.NaN)
                AiTaskState.Running(
                    progress = if (raw.isNaN()) null else raw.toFloat().coerceIn(0f, 1f)
                )
            }

            "succeeded", "success", "completed", "done" -> {
                val modelUrl = json.optString("modelUrl").trim()
                if (modelUrl.isEmpty()) {
                    AiTaskState.Failed("服务端报告成功但没有返回模型地址")
                } else {
                    AiTaskState.Succeeded(
                        modelUrl = modelUrl,
                        suggestedName = json.optString("name").takeIf { it.isNotBlank() }
                    )
                }
            }

            "failed", "error", "cancelled" -> AiTaskState.Failed(
                json.optString("error").takeIf { it.isNotBlank() } ?: "生成失败（服务端未给出原因）"
            )

            else -> AiTaskState.Failed("未知任务状态：$status")
        }
    }

    private fun execute(
        method: String,
        url: String,
        token: String,
        jsonBody: JSONObject?
    ): Result<JSONObject> {
        val requestBuilder = try {
            Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
        } catch (error: IllegalArgumentException) {
            return Result.failure(
                AiServiceException.Protocol("后端地址不合法：${error.message}")
            )
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        when (method) {
            "POST" -> requestBuilder.post(
                (jsonBody?.toString() ?: "{}").toRequestBody(mediaType)
            )

            else -> requestBuilder.get()
        }

        return send(requestBuilder.build())
    }

    /** 发送一个已构造好的请求，并把结果统一归约成 JSON。 */
    private fun send(request: Request): Result<JSONObject> {
        return try {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return Result.failure(
                        AiServiceException.Rejected(
                            code = response.code,
                            message = extractServerMessage(raw) ?: "HTTP ${response.code}"
                        )
                    )
                }
                val json = try {
                    JSONObject(raw)
                } catch (error: Exception) {
                    return Result.failure(
                        AiServiceException.Protocol("服务端返回的不是合法 JSON")
                    )
                }
                Result.success(json)
            }
        } catch (error: IOException) {
            Result.failure(
                AiServiceException.Network("网络请求失败：${error.message}")
            )
        } catch (error: Exception) {
            Result.failure(
                AiServiceException.Network("请求异常：${error.message}")
            )
        }
    }

    /** 从提交响应里取出 taskId；两个提交端点（文本 / 图片）共用。 */
    private fun readTicket(request: Request): Result<AiGenerationTicket> =
        send(request).fold(
            onSuccess = { json ->
                val taskId = json.optString("taskId").trim()
                if (taskId.isEmpty()) {
                    Result.failure(AiServiceException.Protocol("服务端未返回 taskId"))
                } else {
                    Result.success(AiGenerationTicket(taskId))
                }
            },
            onFailure = { error -> Result.failure(error) }
        )

    private fun extractServerMessage(raw: String): String? {
        if (raw.isBlank()) return null
        return try {
            val json = JSONObject(raw)
            json.optString("error")
                .takeIf { it.isNotBlank() }
                ?: json.optString("message").takeIf { it.isNotBlank() }
        } catch (error: Exception) {
            raw.take(200).takeIf { it.isNotBlank() }
        }
    }

    companion object {
        /** 与代理端 IMAGE_MAX_BYTES 保持一致（混元限制 8MB）。 */
        const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    }
}

/** 按当前设置返回可用实现；未配置时返回明确报错的空实现。 */
class Ai3dServiceFactory(
    private val configProvider: () -> AiServiceConfig,
    private val client: OkHttpClient
) {
    fun create(): Ai3dGenerationService {
        val config = configProvider()
        return if (config.isConfigured) {
            ProxyAi3dGenerationService(configProvider, client)
        } else {
            UnconfiguredAi3dGenerationService()
        }
    }
}
