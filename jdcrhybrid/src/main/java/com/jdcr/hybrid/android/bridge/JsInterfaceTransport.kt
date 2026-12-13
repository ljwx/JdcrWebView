package com.jdcr.hybrid.android.bridge

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.annotation.MainThread
import com.jdcr.hybrid.bridge.BridgeChannel
import com.jdcr.hybrid.bridge.BridgeProtocol
import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.bridge.MessageTransport
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** 仅限完全可信、无第三方 frame 的安装包页面。 */
@MainThread
class JsInterfaceTransport private constructor(webView: WebView, timeoutMs: Long, id: String) :
    JsTransport by MessageTransport(InterfaceChannel(webView, id), id, timeoutMs) {
    constructor(webView: WebView, timeoutMs: Long = 15_000) :
            this(webView, timeoutMs, UUID.randomUUID().toString())

    class Endpoint internal constructor(
        private val id: String,
        private val onMessage: (String) -> Unit
    ) {
        @JavascriptInterface
        fun sessionId(): String = id

        @JavascriptInterface
        fun postMessage(raw: String?) {
            if (raw != null && raw.length <= BridgeProtocol.MAX_CHARS) onMessage(raw)
        }
    }
}

private class InterfaceChannel(private val view: WebView, private val id: String) : BridgeChannel {
    private val handler = Handler(Looper.getMainLooper())
    private val queued = AtomicInteger()
    @Volatile
    private var closed = false
    private var bound = false

    override fun bind(receive: (String) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val endpoint = JsInterfaceTransport.Endpoint(id) { raw ->
            if (closed) return@Endpoint
            if (queued.incrementAndGet() > BridgeProtocol.MAX_CALLS * 2) {
                queued.decrementAndGet()
                return@Endpoint
            }
            handler.post {
                queued.decrementAndGet()
                if (!closed) receive(raw)
            }
        }
        view.addJavascriptInterface(endpoint, "JdcrInterface")
        bound = true
    }

    override fun send(raw: String): Boolean {
        if (!bound || closed) return false
        val data = JSONObject.quote(raw).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        val script = """
            (function(p) {
                if (p && p.sessionId === '$id' && typeof p.onmessage === 'function') {
                    p.onmessage({data: $data});
                }
            })(window.JdcrNative);
        """.trimIndent()
        view.evaluateJavascript(script, null)
        return true
    }

    override fun close() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        if (bound) view.removeJavascriptInterface("JdcrInterface")
        bound = false
    }
}
