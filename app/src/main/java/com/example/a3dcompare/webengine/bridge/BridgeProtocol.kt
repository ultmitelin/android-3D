package com.example.a3dcompare.webengine.bridge

import com.example.a3dcompare.data.model.ModelStats as ModelStatsData
import org.json.JSONObject

/** 对比引擎的两个槽位。 */
enum class CompareSlot(val wire: String) {
    A("A"),
    B("B");

    companion object {
        fun fromWire(value: String?): CompareSlot? =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) }
    }
}

/** 三种视图模式，与 compare.js 中的实现一一对应。 */
enum class ViewMode(val wire: String, val label: String) {
    TEXTURE("texture", "纹理"),
    GRAY("gray", "灰模"),
    NORMAL("normal", "法线");

    companion object {
        fun fromWire(value: String?): ViewMode? =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) }

        fun fromStored(value: String?): ViewMode =
            fromWire(value) ?: TEXTURE
    }
}

/**
 * Kotlin -> 网页 的指令。
 *
 * 每条指令对应 compare.js 中的一个 handler；协议版本与报文结构见 assets/.../app/bridge.js。
 */
sealed interface EngineCommand {
    data class LoadModel(
        val slot: CompareSlot,
        val modelId: String,
        val url: String,
        val orientation: String? = null
    ) : EngineCommand

    data class ClearSlot(val slot: CompareSlot) : EngineCommand

    data class SetViewMode(val mode: ViewMode) : EngineCommand

    data class SetSyncEnabled(val enabled: Boolean) : EngineCommand

    /** slot 为 null 表示两个槽位一起重置。 */
    data class ResetCamera(val slot: CompareSlot? = null) : EngineCommand

    /**
     * 单槽位聚焦：只显示 [slot] 并铺满舞台（单模型全屏）；
     * [slot] 为 null 表示恢复左右双槽位。
     */
    data class SetFocusSlot(val slot: CompareSlot?) : EngineCommand

    data class Ping(val nonce: String) : EngineCommand

    data object Dispose : EngineCommand
}

/**
 * 网页 -> Kotlin 的事件。所有字段都做了容错解析：
 * 协议异常不会导致崩溃，只会转成 [EngineEvent.ProtocolError]。
 */
sealed interface EngineEvent {
    data class Ready(val protocolVersion: Int, val replying: String?) : EngineEvent
    data class ModelLoading(val slot: CompareSlot?, val modelId: String?) : EngineEvent
    data class ModelProgress(val slot: CompareSlot?, val progress: Float) : EngineEvent
    data class ModelLoaded(val slot: CompareSlot?, val modelId: String?, val durationMs: Long) : EngineEvent

    /**
     * 模型技术参数（加载完成后由 `model-stats.js` 自动上报）。
     *
     * 载荷里缺失的字段代表「无法可靠获取」，UI 必须显示「暂不可用」而不是 0；
     * [stats] 也为空时说明统计整体失败，不应把槽位当成「没有参数」。
     */
    data class ModelStats(
        val slot: CompareSlot?,
        val modelId: String?,
        val stats: ModelStatsData
    ) : EngineEvent

    data class ModelError(
        val slot: CompareSlot?,
        val modelId: String?,
        val code: String,
        val message: String
    ) : EngineEvent

    data class ViewModeChanged(val mode: String, val ok: Boolean, val reason: String?) : EngineEvent
    data class SlotCleared(val slot: CompareSlot?) : EngineEvent
    data class CameraChanged(val slot: String?, val theta: Float, val phi: Float, val radius: Float) : EngineEvent
    data class UserAction(val action: String, val slot: CompareSlot?, val detail: String?) : EngineEvent
    data class ProtocolError(val code: String, val message: String) : EngineEvent
    data object Disposed : EngineEvent
    data class Unknown(val type: String) : EngineEvent
}

/**
 * 协议编解码。使用 org.json（Android 平台自带），不引入额外序列化依赖。
 *
 * 报文格式：
 *   { "v": 1, "type": "...", "payload": { ... }, "ts": 1700000000000 }
 */
object BridgeCodec {

    const val PROTOCOL_VERSION = 1

    /** 指令 -> JSON 字符串。 */
    fun encode(command: EngineCommand, timestamp: Long = System.currentTimeMillis()): String {
        val type: String
        val payload = JSONObject()

        when (command) {
            is EngineCommand.LoadModel -> {
                type = "loadModel"
                payload.put("slot", command.slot.wire)
                payload.put("modelId", command.modelId)
                payload.put("url", command.url)
                if (!command.orientation.isNullOrBlank()) {
                    payload.put("orientation", command.orientation)
                }
            }

            is EngineCommand.ClearSlot -> {
                type = "clearSlot"
                payload.put("slot", command.slot.wire)
            }

            is EngineCommand.SetViewMode -> {
                type = "setViewMode"
                payload.put("mode", command.mode.wire)
            }

            is EngineCommand.SetSyncEnabled -> {
                type = "setSyncEnabled"
                payload.put("enabled", command.enabled)
            }

            is EngineCommand.ResetCamera -> {
                type = "resetCamera"
                payload.put("slot", command.slot?.wire ?: "all")
            }

            is EngineCommand.SetFocusSlot -> {
                type = "setFocusSlot"
                payload.put("slot", command.slot?.wire ?: "none")
            }

            is EngineCommand.Ping -> {
                type = "ping"
                payload.put("nonce", command.nonce)
            }

            EngineCommand.Dispose -> {
                type = "dispose"
            }
        }

        return JSONObject().apply {
            put("v", PROTOCOL_VERSION)
            put("type", type)
            put("payload", payload)
            put("ts", timestamp)
        }.toString()
    }

    /** 事件 JSON -> 强类型事件。任何解析异常都退化为 [EngineEvent.ProtocolError]，不抛出。 */
    fun decode(raw: String): EngineEvent {
        val envelope = try {
            JSONObject(raw)
        } catch (error: Exception) {
            return EngineEvent.ProtocolError("BAD_JSON", "报文不是合法 JSON")
        }

        val version = envelope.optInt("v", 0)
        val type = envelope.optString("type")
        if (type.isBlank()) {
            return EngineEvent.ProtocolError("NO_TYPE", "报文缺少 type")
        }
        if (version != PROTOCOL_VERSION) {
            return EngineEvent.ProtocolError(
                "VERSION_MISMATCH",
                "协议版本不一致: $version"
            )
        }

        val payload = envelope.optJSONObject("payload") ?: JSONObject()

        return try {
            when (type) {
                "ready" -> EngineEvent.Ready(
                    protocolVersion = payload.optInt("protocolVersion", PROTOCOL_VERSION),
                    replying = payload.optString("replying").takeIf { it.isNotBlank() }
                )

                "modelLoading" -> EngineEvent.ModelLoading(
                    slot = CompareSlot.fromWire(payload.optString("slot")),
                    modelId = payload.optString("modelId").takeIf { it.isNotBlank() }
                )

                "modelProgress" -> EngineEvent.ModelProgress(
                    slot = CompareSlot.fromWire(payload.optString("slot")),
                    progress = payload.optDouble("progress", 0.0)
                        .toFloat()
                        .coerceIn(0f, 1f)
                )

                "modelLoaded" -> EngineEvent.ModelLoaded(
                    slot = CompareSlot.fromWire(payload.optString("slot")),
                    modelId = payload.optString("modelId").takeIf { it.isNotBlank() },
                    durationMs = payload.optLong("durationMs", 0L)
                )

                "modelStats" -> EngineEvent.ModelStats(
                    slot = CompareSlot.fromWire(payload.optString("slot")),
                    modelId = payload.optString("modelId").takeIf { it.isNotBlank() },
                    // stats 缺失时给一个空对象：语义是「统计不到」，不是解析失败
                    stats = payload.optJSONObject("stats")
                        ?.let { ModelStatsData.fromJson(it) }
                        ?: ModelStatsData()
                )

                "modelError" -> EngineEvent.ModelError(
                    slot = CompareSlot.fromWire(payload.optString("slot")),
                    modelId = payload.optString("modelId").takeIf { it.isNotBlank() },
                    code = payload.optString("code").ifBlank { "UNKNOWN" },
                    message = payload.optString("message").ifBlank { "模型加载失败" }
                )

                "viewModeChanged" -> EngineEvent.ViewModeChanged(
                    mode = payload.optString("mode"),
                    ok = payload.optBoolean("ok", false),
                    reason = payload.optString("reason").takeIf { it.isNotBlank() }
                )

                "slotCleared" -> EngineEvent.SlotCleared(
                    slot = CompareSlot.fromWire(payload.optString("slot"))
                )

                "cameraChanged" -> EngineEvent.CameraChanged(
                    slot = payload.optString("slot").takeIf { it.isNotBlank() },
                    theta = payload.optDouble("theta", 0.0).toFloat(),
                    phi = payload.optDouble("phi", 0.0).toFloat(),
                    radius = payload.optDouble("radius", 0.0).toFloat()
                )

                "userAction" -> EngineEvent.UserAction(
                    action = payload.optString("action"),
                    slot = CompareSlot.fromWire(payload.optString("slot")),
                    detail = payload.optString("detail").takeIf { it.isNotBlank() }
                )

                "disposed" -> EngineEvent.Disposed

                "protocolError" -> EngineEvent.ProtocolError(
                    code = payload.optString("code").ifBlank { "PROTOCOL" },
                    message = payload.optString("message")
                )

                else -> EngineEvent.Unknown(type)
            }
        } catch (error: Exception) {
            EngineEvent.ProtocolError("MALFORMED_PAYLOAD", "payload 解析失败: ${error.message}")
        }
    }
}
