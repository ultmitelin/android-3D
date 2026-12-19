package com.example.a3dcompare.core

import com.example.a3dcompare.data.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 格式化与设置模型的纯函数测试。 */
class FormattersTest {

    @Test
    fun `zero bytes`() {
        assertEquals("0 B", Formatters.fileSize(0))
        assertEquals("0 B", Formatters.fileSize(-5))
    }

    @Test
    fun `kilobyte and megabyte formatting`() {
        assertEquals("1.0 KB", Formatters.fileSize(1024))
        assertEquals("1.5 KB", Formatters.fileSize(1536))
        assertEquals("2.0 MB", Formatters.fileSize(2L * 1024 * 1024))
        assertEquals("1.0 GB", Formatters.fileSize(1024L * 1024 * 1024))
    }

    @Test
    fun `compact count keeps small numbers intact`() {
        assertEquals("0", Formatters.compactCount(0))
        assertEquals("999", Formatters.compactCount(999))
    }

    @Test
    fun `compact count scales by thousands`() {
        assertEquals("1.0k", Formatters.compactCount(1_000))
        assertEquals("1.2k", Formatters.compactCount(1_234))
        assertEquals("250k", Formatters.compactCount(250_000))
        assertEquals("1.2M", Formatters.compactCount(1_234_567))
        // 进位边界：不能出现 1000k 这种结果
        assertEquals("1.0M", Formatters.compactCount(999_999))
        assertEquals("1.0B", Formatters.compactCount(999_999_999))
    }

    @Test
    fun `dimension adapts decimals to magnitude`() {
        assertEquals("0", Formatters.dimension(0.0))
        assertEquals("0.0123", Formatters.dimension(0.01234))
        assertEquals("12.35", Formatters.dimension(12.3456))
        assertEquals("1235", Formatters.dimension(1234.56))
        assertEquals("-", Formatters.dimension(Double.NaN))
    }

    @Test
    fun `base name strips extension`() {
        assertEquals("shoe", Formatters.baseName("shoe.glb"))
        assertEquals("noext", Formatters.baseName("noext"))
        assertEquals("上身原图", Formatters.baseName("上身原图.glb"))
    }

    @Test
    fun `ellipsize keeps short text`() {
        assertEquals("abc", Formatters.ellipsize("abc", 10))
        assertEquals("abcd…", Formatters.ellipsize("abcdef", 5))
    }

    @Test
    fun `relative time buckets`() {
        val now = 1_700_000_000_000L
        assertEquals("刚刚", Formatters.relativeTime(now - 1_000L, now))
        assertEquals("5 分钟前", Formatters.relativeTime(now - 5 * 60_000L, now))
        assertEquals("2 小时前", Formatters.relativeTime(now - 2 * 3_600_000L, now))
        assertEquals("3 天前", Formatters.relativeTime(now - 3L * 86_400_000L, now))
    }

    @Test
    fun `ai configuration requires both url and token`() {
        assertFalse(AppSettings().isAiConfigured)
        assertFalse(AppSettings(aiBaseUrl = "https://api.example.com").isAiConfigured)
        assertFalse(AppSettings(aiApiKey = "token").isAiConfigured)
        assertTrue(
            AppSettings(aiBaseUrl = "https://api.example.com", aiApiKey = "token").isAiConfigured
        )
    }

    @Test
    fun `api key is masked`() {
        assertEquals("未设置", AppSettings().maskedApiKey)
        assertEquals("••••", AppSettings(aiApiKey = "12345").maskedApiKey)
        assertEquals("abc••••xyz", AppSettings(aiApiKey = "abcdefxyz").maskedApiKey)
    }

    @Test
    fun `default showcase base url is https`() {
        assertTrue(AppSettings.DEFAULT_SHOWCASE_BASE_URL.startsWith("https://"))
        assertTrue(AppSettings.DEFAULT_SHOWCASE_BASE_URL.endsWith("/"))
    }
}
