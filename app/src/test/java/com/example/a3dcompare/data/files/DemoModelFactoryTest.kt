package com.example.a3dcompare.data.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 示例 GLB 生成器的结构测试。
 *
 * 不仅验证「不抛异常」，还逐字段检查 GLB 容器结构：
 * 魔数、版本、总长度、JSON 块类型/长度、BIN 块类型/长度、对齐。
 * 只要任一字段写错，WebView 里的 model-viewer 就会直接加载失败，所以值得严格断言。
 */
class DemoModelFactoryTest {

    @Test
    fun `cube glb has valid container structure`() {
        assertValidContainer(DemoModelFactory.build(DemoModelFactory.DemoShape.CUBE))
    }

    @Test
    fun `octahedron glb has valid container structure`() {
        assertValidContainer(DemoModelFactory.build(DemoModelFactory.DemoShape.OCTA))
    }

    @Test
    fun `generated glb declares gltf 2 version and json chunk`() {
        val bytes = DemoModelFactory.build(DemoModelFactory.DemoShape.CUBE)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(0x46546C67, buffer.int) // "glTF"
        assertEquals(2, buffer.int)
        assertEquals(bytes.size, buffer.int)

        val jsonChunkLength = buffer.int
        assertEquals(0x4E4F534A, buffer.int) // "JSON"
        assertTrue(jsonChunkLength > 0)
        assertTrue(jsonChunkLength % 4 == 0)

        val jsonBytes = ByteArray(jsonChunkLength)
        buffer.get(jsonBytes)
        val json = String(jsonBytes, Charsets.UTF_8)

        assertTrue(json.contains("\"version\":\"2.0\""))
        assertTrue(json.contains("\"POSITION\""))
        assertTrue(json.contains("\"NORMAL\""))
        assertTrue(json.contains("\"indices\""))
    }

    @Test
    fun `generated glb declares matching buffer byte length`() {
        val bytes = DemoModelFactory.build(DemoModelFactory.DemoShape.CUBE)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.int // magic
        buffer.int // version
        buffer.int // length

        val jsonChunkLength = buffer.int
        buffer.int // json type
        val jsonBytes = ByteArray(jsonChunkLength)
        buffer.get(jsonBytes)
        val json = String(jsonBytes, Charsets.UTF_8)

        val binChunkLength = buffer.int
        val binType = buffer.int
        assertEquals(0x004E4942, binType)
        assertTrue(binChunkLength > 0)

        // JSON 里声明的 byteLength 必须等于 BIN 块长度（补齐后可能多 0~3 字节）
        val declared = Regex("\"byteLength\":(\\d+)").findAll(json)
            .map { it.groupValues[1].toInt() }
            .max()
        assertTrue(declared != null)
        assertTrue(
            "BIN 块长度($binChunkLength) 应不小于声明长度($declared)",
            binChunkLength >= declared!!
        )
    }

    private fun assertValidContainer(bytes: ByteArray) {
        assertTrue("GLB 至少需要 20 字节", bytes.size >= 20)
        assertEquals("总长度必须 4 字节对齐", 0, bytes.size % 4)

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, buffer.int)
        assertEquals(2, buffer.int)
        assertEquals(bytes.size, buffer.int)

        var offset = 12
        var chunkIndex = 0
        while (offset + 8 <= bytes.size) {
            val chunkLength = buffer.getInt(offset)
            val chunkType = buffer.getInt(offset + 4)
            assertTrue("块长度非法: $chunkLength", chunkLength >= 0)
            assertEquals("块长度必须 4 字节对齐", 0, chunkLength % 4)
            offset += 8 + chunkLength
            if (chunkIndex == 0) {
                assertEquals(0x4E4F534A, chunkType)
            } else {
                assertEquals(0x004E4942, chunkType)
            }
            chunkIndex++
        }
        assertEquals("块结构必须刚好铺满文件", bytes.size, offset)
        assertEquals("应包含 JSON 与 BIN 两个块", 2, chunkIndex)
    }
}
