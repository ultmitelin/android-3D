package com.example.a3dcompare.network

import com.example.a3dcompare.data.files.DemoModelFactory
import com.example.a3dcompare.data.model.ModelFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载内容嗅探单测。
 *
 * 重点是「地址写错」这一最常见故障：此时服务端往往返回 200 + HTML，
 * 嗅探必须把它识别为「不是模型」，而不是让下载流程一路走到
 * 「GLB 魔数不正确」这种对用户毫无指引的错误。
 */
class ModelContentSnifferTest {

    @Test
    fun `real glb built by demo factory is detected`() {
        val glb = DemoModelFactory.build(DemoModelFactory.DemoShape.CUBE)
        val verdict = ModelContentSniffer.inspect(glb, minOf(glb.size, 512))

        assertTrue(verdict.isModel)
        assertEquals(ModelFormat.GLB, verdict.format)
        assertFalse(verdict.looksLikeHtml)
    }

    @Test
    fun `gltf json is detected`() {
        val json = """{"asset":{"version":"2.0"},"meshes":[]}""".toByteArray()
        val verdict = ModelContentSniffer.inspect(json, json.size)

        assertTrue(verdict.isModel)
        assertEquals(ModelFormat.GLTF, verdict.format)
        assertTrue(verdict.looksLikeJson)
    }

    @Test
    fun `html error page is not a model`() {
        val html = "<!doctype html><html><body>404 Not Found</body></html>".toByteArray()
        val verdict = ModelContentSniffer.inspect(html, html.size)

        assertFalse(verdict.isModel)
        assertTrue("必须能识别出网页，才能给出「地址写错」的提示", verdict.looksLikeHtml)
    }

    @Test
    fun `leading whitespace and bom are skipped`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val json = "\n\n  {\"asset\":{\"version\":\"2.0\"}}".toByteArray()
        val combined = bom + json

        val verdict = ModelContentSniffer.inspect(combined, combined.size)

        assertTrue(verdict.isModel)
        assertEquals(ModelFormat.GLTF, verdict.format)
    }

    @Test
    fun `empty and blank payloads are rejected`() {
        assertFalse(ModelContentSniffer.inspect(ByteArray(0), 0).isModel)
        assertFalse(ModelContentSniffer.inspect("   \n\t ".toByteArray()).isModel)
    }

    @Test
    fun `truncated glb header shorter than 12 bytes is rejected`() {
        val truncated = byteArrayOf(0x67, 0x6C, 0x54, 0x46, 0x02, 0x00)
        assertFalse(
            "不足 12 字节无法确认 GLB 头，交给后续校验处理",
            ModelContentSniffer.inspect(truncated, truncated.size).isModel
        )
    }

    @Test
    fun `binary garbage is rejected`() {
        val bytes = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B)
        assertFalse(ModelContentSniffer.inspect(bytes, bytes.size).isModel)
    }

    @Test
    fun `extensionOf only accepts model extensions`() {
        assertEquals("glb", ModelContentSniffer.extensionOf("a.GLB"))
        assertEquals("gltf", ModelContentSniffer.extensionOf("dir/b.gltf"))
        assertNull(ModelContentSniffer.extensionOf("a.png"))
        assertNull(ModelContentSniffer.extensionOf("noext"))
        assertNull(ModelContentSniffer.extensionOf(null))
    }
}
