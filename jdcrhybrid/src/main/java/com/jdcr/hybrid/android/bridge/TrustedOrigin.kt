package com.jdcr.hybrid.android.bridge

import java.net.URI

internal class TrustedOrigin(value: String) {
    val rule = requireNotNull(normalize(value)) { "仅支持单个精确 HTTPS 来源" }

    fun matches(source: String): Boolean = normalize(source) == rule

    private fun normalize(value: String): String? {
        if (value.isBlank()) return null
        val uri = try {
            URI(value)
        } catch (_: Exception) {
            return null
        }
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null ||
            uri.rawPath !in listOf("", "/") || uri.rawAuthority?.endsWith(":") == true
        ) return null
        val host = uri.host?.lowercase() ?: return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        return if (port == -1 || port == 443) "https://$host" else "https://$host:$port"
    }
}
