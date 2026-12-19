package com.example.a3dcompare.network

/**
 * AI 3D 生成服务的抽象层。
 *
 * 设计目标：把「第三方能力」隔离在一个可替换的接口后面，页面只依赖本文件，
 * 将来换成 Tripo / Meshy / 混元 / 自建模型时，只替换实现类即可。
 *
 * 重要：本工程**没有内置任何真实的第三方 API Key 或已接通的后端**。
 *  · 未配置时使用 [UnconfiguredAi3dGenerationService]，明确返回「需要配置」错误，
 *    绝不伪造成功结果；
 *  · 配置入口在「个人中心 → AI 服务配置」，协议见仓库根目录 AI_PROXY.md。
 */

/** 服务配置，全部来自用户在设置页填写的值（或你自己的后端代理地址）。 */
data class AiServiceConfig(
    val baseUrl: String,
    val apiKey: String,
    val modelHint: String = ""
) {
    val normalizedBaseUrl: String get() = baseUrl.trim().trimEnd('/')
    val isConfigured: Boolean get() = normalizedBaseUrl.isNotBlank() && apiKey.isNotBlank()
}

/** 生成请求。文本与图片两条路径共用，由 [imageBytes] 是否为空决定走哪条。 */
data class AiGenerationRequest(
    val prompt: String,
    /** 图生 3D 的原始图片字节（已经由调用方读入内存，限制 8MB）。 */
    val imageBytes: ByteArray? = null,
    /** 图片 MIME，如 image/png；仅用于 multipart 声明的 Content-Type。 */
    val imageMime: String? = null,
    /** 原始文件名，仅用于错误提示与 multipart 文件名。 */
    val imageName: String? = null,
    val format: String = "glb"
) {
    // ByteArray 是引用相等，data class 生成的 equals/hashCode 不符合直觉，
    // 显式实现以避免「换了图却判等」这类隐蔽 bug。
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AiGenerationRequest) return false
        return prompt == other.prompt &&
            format == other.format &&
            imageMime == other.imageMime &&
            imageName == other.imageName &&
            (imageBytes?.contentEquals(other.imageBytes ?: ByteArray(0))
                ?: (other.imageBytes == null))
    }

    override fun hashCode(): Int {
        var result = prompt.hashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + (imageMime?.hashCode() ?: 0)
        result = 31 * result + (imageName?.hashCode() ?: 0)
        result = 31 * result + (imageBytes?.contentHashCode() ?: 0)
        return result
    }
}

data class AiGenerationTicket(val taskId: String)

/** 任务状态机：提交 -> 排队 -> 生成中 -> 成功 / 失败。 */
sealed interface AiTaskState {
    data object Queued : AiTaskState
    data class Running(val progress: Float?) : AiTaskState
    data class Succeeded(val modelUrl: String, val suggestedName: String?) : AiTaskState
    data class Failed(val message: String) : AiTaskState
}

/** 全部可预期的失败类型，便于 UI 分类提示（重试 / 去配置 / 提示服务端问题）。 */
sealed class AiServiceException(message: String) : Exception(message) {

    /** 尚未配置后端地址或访问令牌。 */
    class ConfigurationRequired(message: String) : AiServiceException(message)

    /** 网络不可达、超时等。 */
    class Network(message: String) : AiServiceException(message)

    /** 服务端明确拒绝（4xx/5xx）。 */
    class Rejected(val code: Int, message: String) : AiServiceException(message)

    /** 服务端返回的结构与协议不符。 */
    class Protocol(message: String) : AiServiceException(message)

    /** 任务本身失败（生成不出模型）。 */
    class TaskFailed(message: String) : AiServiceException(message)

    /** 该能力尚未接通（例如图片生成 3D 的后端上传接口）。 */
    class Unsupported(message: String) : AiServiceException(message)
}

interface Ai3dGenerationService {

    val isConfigured: Boolean

    /** 用于 UI 展示当前适配的实现（例如 "后端代理"）。 */
    val providerLabel: String

    /** 未配置时展示给用户的操作指引。 */
    fun configurationHint(): String

    /** 提交文本生成 3D 任务。 */
    suspend fun submit(request: AiGenerationRequest): Result<AiGenerationTicket>

    /** 轮询任务状态。 */
    suspend fun poll(ticket: AiGenerationTicket): Result<AiTaskState>

    /**
     * 图片生成 3D（能力预留）。
     *
     * 默认实现返回 [AiServiceException.Unsupported]；当后端提供图片上传 + 图生 3D
     * 端点后，在 Proxy 实现里覆盖此方法即可，UI 无需改动。
     */
    suspend fun submitImage(request: AiGenerationRequest): Result<AiGenerationTicket>
}

/**
 * 未配置时的空实现：所有调用都返回可读的配置指引，而不是假数据。
 */
class UnconfiguredAi3dGenerationService(
    private val reason: String = "尚未配置 AI 3D 生成服务"
) : Ai3dGenerationService {

    override val isConfigured: Boolean = false
    override val providerLabel: String = "未配置"

    override fun configurationHint(): String =
        "请在「个人中心 → AI 服务配置」中填写后端代理地址与访问令牌；" +
            "第三方密钥应保存在你的后端，而不是打进 APK。"

    override suspend fun submit(request: AiGenerationRequest): Result<AiGenerationTicket> =
        Result.failure(AiServiceException.ConfigurationRequired(reason))

    override suspend fun poll(ticket: AiGenerationTicket): Result<AiTaskState> =
        Result.failure(AiServiceException.ConfigurationRequired(reason))

    override suspend fun submitImage(request: AiGenerationRequest): Result<AiGenerationTicket> =
        Result.failure(
            AiServiceException.Unsupported("图片生成 3D 需要后端提供图片上传接口，当前未接通")
        )
}
