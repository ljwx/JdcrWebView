package com.jdcr.hybrid.android

import android.content.Context
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import com.jdcr.hybrid.android.bridge.TrustedOrigin
import com.jdcr.hybrid.android.bridge.WebMessageTransport
import com.jdcr.hybrid.android.engine.SystemWebEngine
import com.jdcr.hybrid.core.HybridBackend
import java.io.ByteArrayInputStream
import java.net.URI

/** 仅用于由接入方完全控制的专用 HTTPS 来源。禁止跨来源资源、页面内跳转和降级。 */
fun httpsPageBackend(context: Context, pageUrl: String): HybridBackend =
    httpsPageBackend(context, pageUrl, "")

/** 与默认 HTTPS 后端使用相同的页面和来源限制。 */
fun httpsPageBackend(context: Context, pageUrl: String, userAgentSuffix: String): HybridBackend {
    val page = URI(pageUrl)
    require(page.host != null && page.rawFragment == null && page.rawPath.isNotEmpty())
    val origin = TrustedOrigin("${page.scheme}://${page.rawAuthority}")
    val engine = SystemWebEngine(context, allowNavigation = { false }) {
        applyUserAgentSuffix(userAgentSuffix)
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    }
    engine.approvedMainPage = { it == pageUrl }
    engine.intercept = { request ->
        val uri = request.url
        if (origin.matches("${uri.scheme}://${uri.encodedAuthority}") &&
            (!request.isForMainFrame || uri.toString() == pageUrl)
        ) null else WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Forbidden",
            emptyMap(),
            ByteArrayInputStream(byteArrayOf())
        )
    }
    return HybridBackend(
        engine = engine,
        createTransport = { WebMessageTransport(engine.view, origin.rule) },
        allowRequest = { request ->
            request.url == pageUrl && (!request.bridgeEnable ||
                    request.allowedMethods != null && WebMessageTransport.isSupported())
        }
    )
}
