package com.example.a3dcompare.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朝向归一化单测。
 *
 * 这一层是「外部数据 -> WebView HTML 属性」的唯一闸门，因此测试重点有两个：
 *  1. 合法输入必须被规范化（Tripo 的 +90° 修正依赖它）；
 *  2. 非法 / 恶意输入必须被拒绝，绝不能原样透传到 WebView。
 */
class ModelOrientationTest {

    @Test
    fun `blank input yields null`() {
        assertNull(ModelOrientation.sanitize(null))
        assertNull(ModelOrientation.sanitize(""))
        assertNull(ModelOrientation.sanitize("   "))
    }

    @Test
    fun `zero rotation is normalized to null`() {
        assertNull(ModelOrientation.sanitize("0deg 0deg 0deg"))
        assertNull(ModelOrientation.sanitize("0 0 0"))
        assertNull(ModelOrientation.sanitize("360deg 720deg -360deg"))
    }

    @Test
    fun `preset tripo orientation is preserved`() {
        assertEquals("0deg 0deg 90deg", ModelOrientation.sanitize("0deg 0deg 90deg"))
    }

    @Test
    fun `degrees unit is optional`() {
        assertEquals("0deg 0deg 90deg", ModelOrientation.sanitize("0 0 90"))
        assertEquals("0deg 0deg 90deg", ModelOrientation.sanitize("0DEG 0deg 90Deg"))
    }

    @Test
    fun `angles wrap into 0 to 360 range`() {
        assertEquals("0deg 0deg 90deg", ModelOrientation.sanitize("0deg 0deg 450deg"))
        assertEquals("0deg 0deg 270deg", ModelOrientation.sanitize("0deg 0deg -90deg"))
    }

    @Test
    fun `fractional angles keep up to three decimals`() {
        assertEquals("0deg 0deg 22.5deg", ModelOrientation.sanitize("0deg 0deg 22.5deg"))
    }

    @Test
    fun `malformed input is rejected`() {
        assertNull(ModelOrientation.sanitize("0deg 0deg"))
        assertNull(ModelOrientation.sanitize("0deg 0deg 90deg 45deg"))
        assertNull(ModelOrientation.sanitize("yaw=90"))
        assertNull(ModelOrientation.sanitize("abc"))
    }

    @Test
    fun `script injection attempts are rejected`() {
        assertNull(ModelOrientation.sanitize("<script>alert(1)</script>"))
        assertNull(ModelOrientation.sanitize("0deg 0deg 90deg\"><script>alert(1)</script>"))
        assertNull(ModelOrientation.sanitize("0deg;behavior:url(x) 0deg 90deg"))
    }

    @Test
    fun `isValid mirrors sanitize`() {
        assertTrue(ModelOrientation.isValid("0deg 0deg 90deg"))
        assertFalse(ModelOrientation.isValid("0deg 0deg 0deg"))
        assertFalse(ModelOrientation.isValid(null))
    }

    @Test
    fun `rotateYaw accumulates and wraps`() {
        assertEquals("0deg 0deg 90deg", ModelOrientation.rotateYaw(null, 90f))
        assertEquals("0deg 0deg 180deg", ModelOrientation.rotateYaw("0deg 0deg 90deg", 90f))
        assertEquals("0deg 0deg 0deg", ModelOrientation.rotateYaw("0deg 0deg 270deg", 90f))
        assertEquals(
            "非法输入按零旋转处理",
            "0deg 0deg 90deg",
            ModelOrientation.rotateYaw("garbage", 90f)
        )
    }
}
