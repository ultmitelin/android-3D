package com.example.a3dcompare.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载地址拼接单测。
 *
 * 这一层负责把「用户可编辑的 JSON 路径」变成可请求的 URL，两个历史坑必须锁住：
 *  1. `#` 被当成 fragment，导致请求路径被截断（服务器返回 404）；
 *  2. 结尾缺少 `/` 时，相对路径吃掉了 base 的最后一段。
 */
class RemoteUrlTest {

    @Test
    fun `normalize adds https scheme`() {
        assertEquals("https://example.com/a.glb", RemoteUrl.normalize("example.com/a.glb"))
        assertEquals("https://example.com/a.glb", RemoteUrl.normalize("  https://example.com/a.glb  "))
    }

    @Test
    fun `normalize rejects non http schemes and blanks`() {
        assertNull(RemoteUrl.normalize(null))
        assertNull(RemoteUrl.normalize("   "))
        assertNull(RemoteUrl.normalize("content://media/external/1"))
        assertNull(RemoteUrl.normalize("file:///sdcard/a.glb"))
    }

    @Test
    fun `join appends to base with trailing slash`() {
        val url = RemoteUrl.join("https://host/models/", "group-01/pixal3d.glb")
        assertEquals("https://host/models/group-01/pixal3d.glb", url)
    }

    @Test
    fun `join keeps base last segment when slash is missing`() {
        val url = RemoteUrl.join("https://host/models", "group-01/pixal3d.glb")
        assertEquals("https://host/models/group-01/pixal3d.glb", url)
    }

    @Test
    fun `join does not produce double slash`() {
        val url = RemoteUrl.join("https://host/models/", "/group-01/pixal3d.glb")
        assertEquals("https://host/models/group-01/pixal3d.glb", url)
    }

    @Test
    fun `chinese file name round trips through encoding`() {
        val url = RemoteUrl.join(
            "https://host/models/",
            "showcase/ZangSiShiCong_Skin-Pixal3D+Hy贴图.glb"
        )
        val last = url!!.toHttpUrlOrNull()!!.pathSegments.last()
        assertEquals("中文文件名必须能原样解码回来", "ZangSiShiCong_Skin-Pixal3D+Hy贴图.glb", last)
    }

    @Test
    fun `hash sign in path is encoded instead of truncating`() {
        val url = RemoteUrl.join("https://host/models/", "group-01/a#b.glb")
        val parsed = url!!.toHttpUrlOrNull()!!
        assertEquals("路径里的 # 不能被当成 fragment", "", parsed.fragment.orEmpty())
        assertEquals("/models/group-01/a#b.glb", parsed.encodedPath.let {
            // encodedPath 会保留 %23，这里用解码后的路径做断言
            parsed.pathSegments.joinToString("/", "/") { it }
        })
    }

    @Test
    fun `already encoded path is not double encoded`() {
        val url = RemoteUrl.join("https://host/models/", "group-01/a%20b.glb")
        assertTrue("不应出现 %2520", url!!.contains("%20"))
        assertEquals(false, url.contains("%2520"))
    }

    @Test
    fun `fileNameOf decodes last segment`() {
        assertEquals(
            "a.glb",
            RemoteUrl.fileNameOf("https://host/models/group-01/a.glb")
        )
        assertNull(RemoteUrl.fileNameOf("https://host/"))
        assertNull(RemoteUrl.fileNameOf("not a url"))
    }

    @Test
    fun `join returns null on unusable base`() {
        assertNull(RemoteUrl.join(null, "a.glb"))
        assertNull(RemoteUrl.join("content://x", "a.glb"))
    }
}
