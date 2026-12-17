package com.jdcr.hybrid.android.bridge

import android.webkit.WebView
import androidx.annotation.MainThread
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.jdcr.hybrid.bridge.BridgeChannel
import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.bridge.MessageTransport
import java.util.UUID

/** 每个文档只接收指定 HTTPS 来源主框架的字符串消息。 */
@MainThread
class WebMessageTransport(
    webView: WebView,
    origin: String,
    timeoutMs: Long = 15_000
) : JsTransport by MessageTransport(
    WebMessageChannel(webView, TrustedOrigin(origin)), UUID.randomUUID().toString(), timeoutMs
) {
    companion object {
        fun isSupported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    }
}

private class WebMessageChannel(
    private val view: WebView,
    private val origin: TrustedOrigin
) : BridgeChannel {
    private var proxy: JavaScriptReplyProxy? = null
    private var bound = false

    override fun bind(receive: (String) -> Unit) {
        check(WebMessageTransport.isSupported()) { "当前 WebView 不支持 WebMessageListener" }
        WebViewCompat.addWebMessageListener(
            view,
            "JdcrNative",
            setOf(origin.rule)
        ) { _, message, source, mainFrame, reply ->
            if (!bound || !mainFrame || !origin.matches(source.toString())) return@addWebMessageListener
            if (message.type != WebMessageCompat.TYPE_STRING) return@addWebMessageListener
            if (proxy != null && proxy !== reply) return@addWebMessageListener
            proxy = reply
            message.data?.let(receive)
        }
        bound = true
    }

    override fun send(raw: String): Boolean {
        val target = proxy ?: return false
        target.postMessage(raw)
        return true
    }

    override fun close() {
        proxy = null
        if (!bound) return
        bound = false
        WebViewCompat.removeWebMessageListener(view, "JdcrNative")
    }
}
