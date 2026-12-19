package com.example.a3dcompare.data.files

import com.example.a3dcompare.data.model.ModelFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 校验器单测：覆盖「合法 GLB / 非法魔数 / 截断长度 / 非 JSON 的 gltf / 外部依赖告警」。
 *
 * 这些用例直接跑在 JVM 上（org.json 由 testImplementation 提供真实实现），
 * 不需要模拟器，属于第八阶段「可执行的自动化测试」。
 */
class ModelValidatorTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `demo glb passes validation`() {
        val file = temp.newFile("cube.glb")
        file.writeBytes(DemoModelFactory.build(DemoModelFactory.DemoShape.CUBE))

        val outcome = ModelValidator.validate(file)

        assertTrue("示例模型必须是合法 GLB", outcome.valid)
        assertEquals(ModelFormat.GLB, outcome.format)
        assertNull(outcome.warning)
        assertNull(outcome.reason)
    }

    @Test
    fun `octahedron demo glb passes validation`() {
        val file = temp.newFile("octa.glb")
        file.writeBytes(DemoModelFactory.build(DemoModelFactory.DemoShape.OCTA))

        val outcome = ModelValidator.validate(file)

        assertTrue(outcome.valid)
        assertEquals(ModelFormat.GLB, outcome.format)
    }

    @Test
    fun `file with wrong magic is rejected`() {
        val file = temp.newFile("fake.glb")
        file.writeBytes(ByteArray(32) { 0x41.toByte() })

        val outcome = ModelValidator.validate(file)

        assertFalse(outcome.valid)
        assertNotNull(outcome.reason)
        assertTrue(outcome.reason!!.contains("魔数"))
    }

    @Test
    fun `empty file is rejected`() {
        val file = temp.newFile("empty.glb")

        val outcome = ModelValidator.validate(file)

        assertFalse(outcome.valid)
    }

    @Test
    fun `glb with mismatched declared length still loads but warns`() {
        val payload = DemoModelFactory.build(DemoModelFactory.DemoShape.CUBE).copyOf()
        // 篡改头部 length 字段（偏移 8..11，小端）
        payload[8] = 0.toByte()
        payload[9] = 0.toByte()
        payload[10] = 1.toByte()
        payload[11] = 0.toByte()
        val file = temp.newFile("truncated.glb")
        file.writeBytes(payload)

        val outcome = ModelValidator.validate(file)

        assertTrue(outcome.valid)
        assertTrue("长度不一致必须给出告警", outcome.warning != null)
    }

    @Test
    fun `gltf without asset version is rejected`() {
        val file = temp.newFile("bad.gltf")
        file.writeText("""{"scenes":[]}""")

        val outcome = ModelValidator.validate(file)

        assertFalse(outcome.valid)
        assertTrue(outcome.reason!!.contains("asset.version"))
    }

    @Test
    fun `gltf referencing external bin produces warning`() {
        val file = temp.newFile("external.gltf")
        file.writeText(
            """
            {
              "asset": {"version": "2.0"},
              "buffers": [{"uri": "scene.bin", "byteLength": 1024}],
              "images": [{"uri": "texture.png"}],
              "scenes": [{"nodes": []}]
            }
            """.trimIndent()
        )

        val outcome = ModelValidator.validate(file)

        assertTrue(outcome.valid)
        assertEquals(ModelFormat.GLTF, outcome.format)
        assertNotNull(outcome.warning)
        assertTrue(outcome.warning!!.contains("外部资源"))
    }

    @Test
    fun `gltf with embedded data uri has no warning`() {
        val file = temp.newFile("embedded.gltf")
        file.writeText(
            """
            {
              "asset": {"version": "2.0"},
              "buffers": [{"uri": "data:application/octet-stream;base64,AAAA", "byteLength": 3}]
            }
            """.trimIndent()
        )

        val outcome = ModelValidator.validate(file)

        assertTrue(outcome.valid)
        assertNull(outcome.warning)
    }

    @Test
    fun `unsupported extension is rejected`() {
        val file = temp.newFile("model.obj")
        file.writeText("v 0 0 0")

        val outcome = ModelValidator.validate(file)

        assertFalse(outcome.valid)
        assertTrue(outcome.reason!!.contains("扩展名"))
    }
}
