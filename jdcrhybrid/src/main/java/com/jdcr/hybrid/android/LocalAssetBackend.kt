package com.jdcr.hybrid.android

import android.content.Context
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import com.jdcr.hybrid.android.bridge.BridgeMode
import com.jdcr.hybrid.android.bridge.JsInterfaceTransport
import com.jdcr.hybrid.android.bridge.WebMessageTransport
import com.jdcr.hybrid.android.engine.SystemWebEngine
import com.jdcr.hybrid.core.HybridBackend
import java.io.ByteArrayInputStream

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val PREFIX = "$ORIGIN/assets/"
private const val LEGACY = "file:///android_asset/"
private val htmlPath = Regex("(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+[.]html")

/** 仅加载随包发布的可信 HTML。旧的 file URL 在进入 WebView 前映射为 HTTPS。 */
fun localAssetBackend(context: Context, mode: BridgeMode = BridgeMode.AUTO): HybridBackend =
    localAssetBackend(context, mode, "")

/** 后缀在引擎创建时应用一次，预加载和领取使用同一份 UA。 */
fun localAssetBackend(
    context: Context,
    mode: BridgeMode = BridgeMode.AUTO,
    userAgentSuffix: String
): HybridBackend {
    val loader = WebViewAssetLoader.Builder()
        .addPathHandler(
            "/assets/",
            WebViewAssetLoader.AssetsPathHandler(context.applicationContext)
        )
        .build()
    val engine = SystemWebEngine(context, allowNavigation = { false }) {
        applyUserAgentSuffix(userAgentSuffix)
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        blockNetworkLoads = true
    }
    engine.resolveUrl =
        { url -> if (url.startsWith(LEGACY)) PREFIX + url.removePrefix(LEGACY) else url }
    engine.intercept = { request ->
        val response = loader.shouldInterceptRequest(request.url)
        if (response == null) {
            WebResourceResponse(
                "text/plain",
                "UTF-8",
                404,
                "Not Found",
                emptyMap(),
                ByteArrayInputStream(byteArrayOf())
            )
        } else {
            if (request.isForMainFrame) {
                response.responseHeaders = mapOf(
                    "Content-Security-Policy" to "default-src 'self'; script-src 'self' 'unsafe-inline'; " +
                            "style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; " +
                            "frame-src 'none'; base-uri 'none'; form-action 'none'"
                )
            }
            response
        }
    }
    return HybridBackend(
        engine = engine,
        createTransport = {
            val supported = mode != BridgeMode.JS_INTERFACE && WebMessageTransport.isSupported()
            if (mode.forLocalAssets(supported) == BridgeMode.WEB_MESSAGE) {
                WebMessageTransport(engine.view, ORIGIN)
            } else {
                JsInterfaceTransport(engine.view)
            }
        },
        allowRequest = { request ->
            val url = engine.resolveUrl(request.url)
            url.startsWith(PREFIX) && htmlPath.matches(url.removePrefix(PREFIX)) &&
                    (!request.bridgeEnable || mode != BridgeMode.WEB_MESSAGE || WebMessageTransport.isSupported())
        }
    )
}
