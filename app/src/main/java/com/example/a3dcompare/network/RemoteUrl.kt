package com.example.a3dcompare.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 下载地址的解析与拼接。
 *
 * 为什么需要：示例目录里的路径来自用户可编辑的 JSON，其中可能出现
 * 中文、空格、`+`、`#` 等字符（例如 `showcase/ZangSiShiCong_Skin-Pixal3D+Hy贴图.glb`）。
 *
 * 两种朴素做法都是错的：
 *  · 直接字符串拼接：`#` 会被当成 fragment，请求路径被静默截断；
 *  · `HttpUrl.resolve`：`resolve` 同样按 URL 语义解释相对引用，
 *    `a#b.glb` 会被拆成 path=`a` + fragment=`b.glb`。
 *
 * 因此这里**逐段**调用 `addPathSegment`，由 OkHttp 负责百分号编码，
 * `#`、`?`、空格、中文都会被正确转义而不会改变 URL 结构。
 */
object RemoteUrl {

    /** 形如 `%20` 的空格/中文已编码片段。 */
    private val PERCENT_ESCAPE = Regex("%[0-9a-fA-F]{2}")

    /**
     * 规范化用户输入的地址。
     *
     * 允许省略协议（自动补 `https://`），但拒绝无法解析或非 http(s) 的输入。
     */
    fun normalize(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) {
            return null
        }
        val withScheme = when {
            text.startsWith("http://", ignoreCase = true) -> text
            text.startsWith("https://", ignoreCase = true) -> text
            // 其它协议（content://、file:// 等）在本工程一律不支持
            text.contains("://") -> return null
            else -> "https://$text"
        }
        return withScheme.toHttpUrlOrNull()?.toString()
    }

    /**
     * 把相对路径拼到 baseUrl 上。
     *
     * baseUrl 缺少结尾 `/` 时自动补齐，否则「最后一段」会被相对路径替换掉
     * （`https://host/models` + `group-01/a.glb` 会变成 `https://host/group-01/a.glb`）。
     *
     * 若路径里已经含有 `%xx` 转义，则视为「已编码」并交给 `resolve`，
     * 避免把 `%` 二次转义成 `%25`。
     */
    fun join(baseUrl: String?, relativePath: String?): String? {
        val base = normalize(baseUrl) ?: return null
        val path = relativePath?.trim().orEmpty().trimStart('/')
        if (path.isEmpty()) {
            return base
        }

        // 已编码路径：交给 resolve，保持原有的转义序列
        if (PERCENT_ESCAPE.containsMatchIn(path)) {
            val withSlash = if (base.endsWith("/")) base else "$base/"
            return withSlash.toHttpUrlOrNull()?.resolve(path)?.toString()
        }

        // 原始路径：去掉结尾 '/' 避免生成 '//'，再逐段编码
        val builder = base.trimEnd('/').toHttpUrlOrNull()?.newBuilder() ?: return null
        path.split('/')
            .filter { it.isNotEmpty() }
            .forEach { segment -> builder.addPathSegment(segment) }
        return builder.build().toString()
    }

    /** 取 URL 末段的文件名（已解码）；没有可用末段时返回 null。 */
    fun fileNameOf(url: String?): String? {
        val parsed: HttpUrl = normalize(url)?.toHttpUrlOrNull() ?: return null
        val last = parsed.pathSegments.lastOrNull()?.trim().orEmpty()
        return last.ifEmpty { null }
    }
}
