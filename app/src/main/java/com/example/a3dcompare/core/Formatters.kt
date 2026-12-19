package com.example.a3dcompare.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 通用格式化工具：UI 层与测试共用，避免各处重复实现。 */
object Formatters {

    private val byteUnits = arrayOf("B", "KB", "MB", "GB", "TB")

    /** 人类可读的文件体积，例如 "12.4 MB"。 */
    fun fileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < byteUnits.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit == 0) {
            "${value.toLong()} ${byteUnits[unit]}"
        } else {
            String.format(Locale.US, "%.1f %s", value, byteUnits[unit])
        }
    }

    /** 毫秒时间戳 -> "2026-11-20 10:30"；非法值返回 "-"。 */
    fun dateTime(timestamp: Long?): String {
        if (timestamp == null || timestamp <= 0L) return "-"
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return formatter.format(Date(timestamp))
    }

    /** 相对时间描述，用于「最近查看」列表。 */
    fun relativeTime(timestamp: Long?, now: Long = System.currentTimeMillis()): String {
        if (timestamp == null || timestamp <= 0L) return "-"
        val delta = now - timestamp
        return when {
            delta < 0 -> "刚刚"
            delta < 60_000L -> "刚刚"
            delta < 3_600_000L -> "${delta / 60_000L} 分钟前"
            delta < 86_400_000L -> "${delta / 3_600_000L} 小时前"
            delta < 30L * 86_400_000L -> "${delta / 86_400_000L} 天前"
            else -> dateTime(timestamp)
        }
    }

    /**
     * 紧凑计数：顶点数 / 三角面数这类大数字用，避免把界面撑破。
     *
     * 示例：999 -> "999"，1000 -> "1.0k"，1234 -> "1.2k"，1234567 -> "1.2M"。
     * 阈值用 999.95 而不是 1000，保证 999999 进位成 "1.0M" 而不是 "1000k"。
     */
    fun compactCount(value: Long): String {
        if (value < 0L) return "-"
        if (value < 1000L) return value.toString()
        val units = arrayOf("k", "M", "B", "T")
        var scaled = value.toDouble()
        var unit = -1
        while (scaled >= 999.95 && unit < units.lastIndex) {
            scaled /= 1000.0
            unit++
        }
        val text = if (scaled >= 100.0) {
            String.format(Locale.US, "%.0f", scaled)
        } else {
            String.format(Locale.US, "%.1f", scaled)
        }
        return text + units[unit]
    }

    /**
     * 模型尺寸 / 表面积这类量级跨度很大的数值：按量级选择小数位。
     * 模型单位没有物理含义，小数位只服务于「同屏可比」。
     */
    fun dimension(value: Double): String = when {
        !value.isFinite() -> "-"
        value == 0.0 -> "0"
        kotlin.math.abs(value) >= 1000.0 -> String.format(Locale.US, "%.0f", value)
        kotlin.math.abs(value) >= 1.0 -> String.format(Locale.US, "%.2f", value)
        else -> String.format(Locale.US, "%.4f", value)
    }

    /** 去掉扩展名的展示名。 */
    fun baseName(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }

    /** 截断过长文本，避免列表被超长模型名撑破。 */
    fun ellipsize(text: String, max: Int): String =
        if (text.length <= max) text else text.take((max - 1).coerceAtLeast(1)) + "…"
}
