package com.example.a3dcompare.data.showcase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 在线示例目录解析单测。
 *
 * 覆盖三类风险：
 *  1. 目录是外部输入，残缺条目不能让整个列表失效；
 *  2. orientation 必须经过归一化，且非法值必须被丢弃（而不是透传给 WebView）；
 *  3. APK 里真实打包的 catalog.json 本身必须可解析——这是最容易悄悄写坏的地方。
 */
class ShowcaseCatalogParserTest {

    @Test
    fun `parses valid items and skips broken ones`() {
        val raw = """
            {
              "version": 2,
              "items": [
                { "id": "a", "title": "A", "category": "鞋服", "path": "g1/a.glb",
                  "description": "d", "approxSizeMb": 12, "orientation": "0deg 0deg 90deg" },
                { "id": "", "path": "g1/broken.glb" },
                { "id": "c" },
                { "id": "d", "path": "g1/d.glb" }
              ]
            }
        """.trimIndent()

        val items = ShowcaseCatalogParser.parse(raw)

        assertEquals("缺 id 或缺 path 的条目应被跳过", 2, items.size)
        assertEquals("a", items[0].id)
        assertEquals("0deg 0deg 90deg", items[0].orientation)
        assertEquals("d", items[1].id)
        assertNull("未声明 orientation 时应为 null", items[1].orientation)
        assertEquals("缺 title 时回退为 id", "d", items[1].title)
        assertEquals("缺 category 时给出默认值", "在线示例", items[1].category)
    }

    @Test
    fun `illegal orientation is dropped instead of propagated`() {
        val raw = """
            { "items": [ { "id": "x", "path": "x.glb",
              "orientation": "0deg 0deg 90deg\"><script>alert(1)</script>" } ] }
        """.trimIndent()

        val items = ShowcaseCatalogParser.parse(raw)

        assertEquals(1, items.size)
        assertNull("非法朝向必须被丢弃", items[0].orientation)
    }

    @Test
    fun `broken json yields empty list instead of throwing`() {
        assertTrue(ShowcaseCatalogParser.parse("not json").isEmpty())
        assertTrue(ShowcaseCatalogParser.parse("{}").isEmpty())
    }

    @Test
    fun `shipped catalog asset parses`() {
        val candidates = listOf(
            File("src/main/assets/showcase/catalog.json"),
            File("app/src/main/assets/showcase/catalog.json")
        )
        val file = candidates.firstOrNull { it.isFile }
        assumeTrue("在找不到 catalog.json 的工作目录下跳过（仅做构建期校验）", file != null)

        val items = ShowcaseCatalogParser.parse(file!!.readText(Charsets.UTF_8))

        assertTrue("内置示例目录不应为空", items.isNotEmpty())
        assertTrue("每条都必须有可用路径", items.all { it.path.isNotBlank() })

        val tripo = items.firstOrNull { it.id == "g01-tripo" }
        if (tripo != null) {
            assertEquals(
                "Tripo 模型沿用原引擎 PRESET 的 +90° 偏航修正",
                "0deg 0deg 90deg",
                tripo.orientation
            )
        }
    }
}
