package com.jdcr.hybrid.jsAdapter

import android.webkit.JavascriptInterface
import com.jdcr.hybrid.engine.JdcrWebEngine
import com.jdcr.hybrid.transport.JdcrJsCall
import com.jdcr.hybrid.transport.JdcrJsTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull

class EditorJsInterfaceAdapter(private val webEngine: JdcrWebEngine) : JdcrJsTransport {

    private val namespace = "test"
    private var listener: ((JdcrJsCall) -> Unit)? = null
    private var closed = false

    override fun bind(onCall: (JdcrJsCall) -> Unit) {
        check(!closed)
        listener = onCall
        webEngine.addJavascriptInterface(Endpoint { raw ->
            val payload = try {
                Json.parseToJsonElement(raw)
            } catch (_: IllegalArgumentException) {
                JsonNull
            }
            listener?.invoke(JdcrJsCall("$namespace.on", payload))
        }, namespace)
    }

    override fun close() {
        if (closed) return
        closed = true
        listener = null
        webEngine.removeJavascriptInterface(namespace)
    }

    class Endpoint(private val onPayload: (String) -> Unit) {

        @JavascriptInterface
        fun on(payload: String?) {
            if (payload != null) onPayload(payload)
        }

    }

}