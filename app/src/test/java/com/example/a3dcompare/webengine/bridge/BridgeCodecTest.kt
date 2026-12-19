package com.example.a3dcompare.webengine.bridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桥协议编解码测试。
 *
 * 覆盖：指令字段完整性、事件解析、未知类型、畸形 JSON、协议版本不匹配。
 * 协议一旦错位，表现会是「点了没反应」，很难从 UI 上定位，因此这里做严格断言。
 */
class BridgeCodecTest {

    @Test
    fun `load model command carries slot model id and url`() {
        val json = BridgeCodec.encode(
            EngineCommand.LoadModel(
                slot = CompareSlot.B,
                modelId = "model-1",
                url = "https://appassets.androidplatform.net/models/uuid.glb",
                orientation = "0deg 0deg 90deg"
            ),
            timestamp = 1_700_000_000_000L
        )

        val envelope = JSONObject(json)
        assertEquals(BridgeCodec.PROTOCOL_VERSION, envelope.getInt("v"))
        assertEquals("loadModel", envelope.getString("type"))
        assertEquals(1_700_000_000_000L, envelope.getLong("ts"))

        val payload = envelope.getJSONObject("payload")
        assertEquals("B", payload.getString("slot"))
        assertEquals("model-1", payload.getString("modelId"))
        assertEquals(
            "https://appassets.androidplatform.net/models/uuid.glb",
            payload.getString("url")
        )
        assertEquals("0deg 0deg 90deg", payload.getString("orientation"))
    }

    @Test
    fun `load model without orientation omits the field`() {
        val json = BridgeCodec.encode(
            EngineCommand.LoadModel(CompareSlot.A, "id", "https://x/y.glb")
        )
        val payload = JSONObject(json).getJSONObject("payload")
        assertFalse(payload.has("orientation"))
    }

    @Test
    fun `set view mode and sync commands are encoded`() {
        val modeJson = JSONObject(BridgeCodec.encode(EngineCommand.SetViewMode(ViewMode.NORMAL)))
        assertEquals("setViewMode", modeJson.getString("type"))
        assertEquals("normal", modeJson.getJSONObject("payload").getString("mode"))

        val syncJson = JSONObject(BridgeCodec.encode(EngineCommand.SetSyncEnabled(false)))
        assertEquals("setSyncEnabled", syncJson.getString("type"))
        assertFalse(syncJson.getJSONObject("payload").getBoolean("enabled"))
    }

    @Test
    fun `reset camera with null slot means all`() {
        val json = JSONObject(BridgeCodec.encode(EngineCommand.ResetCamera(null)))
        assertEquals("resetCamera", json.getString("type"))
        assertEquals("all", json.getJSONObject("payload").getString("slot"))
    }

    @Test
    fun `decode model loaded event`() {
        val raw = """
            {"v":1,"type":"modelLoaded","payload":{"slot":"A","modelId":"m1","durationMs":1234}}
        """.trimIndent()

        val event = BridgeCodec.decode(raw)

        assertTrue(event is EngineEvent.ModelLoaded)
        event as EngineEvent.ModelLoaded
        assertEquals(CompareSlot.A, event.slot)
        assertEquals("m1", event.modelId)
        assertEquals(1234L, event.durationMs)
    }

    @Test
    fun `decode model error event`() {
        val raw = """
            {"v":1,"type":"modelError","payload":{"slot":"B","modelId":"m2","code":"loadfailure","message":"404"}}
        """.trimIndent()

        val event = BridgeCodec.decode(raw)

        assertTrue(event is EngineEvent.ModelError)
        event as EngineEvent.ModelError
        assertEquals(CompareSlot.B, event.slot)
        assertEquals("loadfailure", event.code)
        assertEquals("404", event.message)
    }

    @Test
    fun `decode model stats event`() {
        val raw = """
            {"v":1,"type":"modelStats","payload":{"slot":"A","modelId":"m1","stats":{
              "vertexCount":25000,"uniqueVertexCount":20000,"triangleCount":48000,
              "meshCount":12,"nodeCount":18,"materialCount":5,"textureCount":2,
              "fileSizeBytes":8600000,"textureTotalPixels":2048,"drawCalls":14,
              "drawCallsExact":false,"hasAnimation":true,"animationCount":1,
              "hasSkeleton":true,"skinnedMeshCount":3,
              "boundingBox":{"x":120,"y":80,"z":45},
              "surfaceArea":null,
              "textures":[{"name":"map","width":2048,"height":1024},{"name":"normalMap","width":null,"height":null}],
              "texturePending":1,"truncated":false
            }}}
        """.trimIndent()

        val event = BridgeCodec.decode(raw)

        assertTrue(event is EngineEvent.ModelStats)
        val stats = (event as EngineEvent.ModelStats).stats
        assertEquals(CompareSlot.A, event.slot)
        assertEquals(25_000L, stats.vertexCount)
        assertEquals(48_000L, stats.triangleCount)
        assertEquals(5, stats.materialCount)
        assertEquals(2, stats.textureCount)
        assertEquals(120.0, stats.boundingBox!!.x, 0.0001)
        assertEquals(2, stats.textures.size)
        assertEquals(2048, stats.textures[0].width ?: -1)
        assertNull(stats.textures[1].width)
        // JSON 里的 null 必须解析成 null（= 暂不可用），绝不能退化成 0
        assertNull(stats.surfaceArea)
        assertEquals(1, stats.texturePending)
        assertFalse(stats.drawCallsExact)
    }

    @Test
    fun `model stats marks unavailable when engine reports no scene`() {
        val raw = """{"v":1,"type":"modelStats","payload":{"slot":"A","stats":{"available":false}}}"""

        val stats = (BridgeCodec.decode(raw) as EngineEvent.ModelStats).stats

        // 引擎明确说「没拿到场景」，不能被当成「这个模型真的没有几何」
        assertFalse(stats.available)
        assertNull(stats.triangleCount)
    }

    @Test
    fun `model stats defaults to available when flag is absent`() {
        val raw = """{"v":1,"type":"modelStats","payload":{"slot":"A","stats":{"triangleCount":10}}}"""

        val stats = (BridgeCodec.decode(raw) as EngineEvent.ModelStats).stats

        assertTrue(stats.available)
    }

    @Test
    fun `model stats without payload degrades to empty stats`() {
        val event = BridgeCodec.decode("""{"v":1,"type":"modelStats","payload":{"slot":"B"}}""")
        assertTrue(event is EngineEvent.ModelStats)
        val stats = (event as EngineEvent.ModelStats).stats
        assertEquals(CompareSlot.B, event.slot)
        assertNull(stats.triangleCount)
        assertNull(stats.materialCount)
        assertTrue(stats.textures.isEmpty())
    }

    @Test
    fun `decode progress is clamped`() {
        val raw = """{"v":1,"type":"modelProgress","payload":{"slot":"A","progress":1.8}}"""
        val event = BridgeCodec.decode(raw)
        assertTrue(event is EngineEvent.ModelProgress)
        assertEquals(1f, (event as EngineEvent.ModelProgress).progress, 0.0001f)
    }

    @Test
    fun `decode ready event`() {
        val raw = """{"v":1,"type":"ready","payload":{"protocolVersion":1}}"""
        val event = BridgeCodec.decode(raw)
        assertTrue(event is EngineEvent.Ready)
        assertEquals(1, (event as EngineEvent.Ready).protocolVersion)
    }

    @Test
    fun `unknown type becomes Unknown event`() {
        val event = BridgeCodec.decode("""{"v":1,"type":"somethingNew","payload":{}}""")
        assertTrue(event is EngineEvent.Unknown)
        assertEquals("somethingNew", (event as EngineEvent.Unknown).type)
    }

    @Test
    fun `malformed json becomes protocol error`() {
        val event = BridgeCodec.decode("not-a-json")
        assertTrue(event is EngineEvent.ProtocolError)
        assertEquals("BAD_JSON", (event as EngineEvent.ProtocolError).code)
    }

    @Test
    fun `version mismatch becomes protocol error`() {
        val event = BridgeCodec.decode("""{"v":99,"type":"ready","payload":{}}""")
        assertTrue(event is EngineEvent.ProtocolError)
        assertEquals("VERSION_MISMATCH", (event as EngineEvent.ProtocolError).code)
    }

    @Test
    fun `missing type becomes protocol error`() {
        val event = BridgeCodec.decode("""{"v":1,"payload":{}}""")
        assertTrue(event is EngineEvent.ProtocolError)
        assertEquals("NO_TYPE", (event as EngineEvent.ProtocolError).code)
    }

    @Test
    fun `dispose command has empty payload`() {
        val json = JSONObject(BridgeCodec.encode(EngineCommand.Dispose))
        assertEquals("dispose", json.getString("type"))
        assertEquals(0, json.getJSONObject("payload").length())
    }

    @Test
    fun `slot parsing is case insensitive and tolerant`() {
        assertEquals(CompareSlot.A, CompareSlot.fromWire("a"))
        assertEquals(CompareSlot.B, CompareSlot.fromWire("B"))
        assertNull(CompareSlot.fromWire("C"))
        assertNull(CompareSlot.fromWire(null))
    }
}
