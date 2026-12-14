package com.jdcr.hybrid.android

import android.webkit.WebSettings

/** 仅在创建 WebView 的 settings 配置中调用，保留系统 UA。 */
internal fun WebSettings.applyUserAgentSuffix(suffix: String) {
    if (suffix.isBlank()) return
    val current = userAgentString
    val updated = appendUserAgentSuffix(current, suffix)
    if (updated != current) userAgentString = updated
}

internal fun appendUserAgentSuffix(current: String, suffix: String): String {
    val value = suffix.trim()
    if (value.isEmpty() || current == value || current.endsWith(" $value")) return current
    return if (current.isBlank()) value else "$current $value"
}
