package com.jdcr.hybrid.adapter.bridge

import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.jdcr.hybrid.Hybrid
import com.jdcr.hybrid.Transport
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A bridge for one main document. The page opts in by loading jdcr-hybrid.js. */
class WebMessageTransport(
    private val webView: WebView,
    allowedOrigins: Set<String>,
    private val environment: Hybrid.Environment
) : Transport {
    private val origins = allowedOrigins.mapTo(linkedSetOf(), ::httpsOrigin)
    private val listenerName = "JdcrNative_" + UUID.randomUUID().toString().replace("-", "")
    private val scope = CoroutineScope(SupervisorJob() + environment.uiDispatcher)
    private val ready = CompletableDeferred<Unit>()
    private val outgoing = mutableMapOf<String, CompletableDeferred<JsonElement>>()
    private val incoming = mutableSetOf<String>()

    private var documentStartScript: ScriptHandler? = null
    private var closed = false
    private var nextId = 0L
    private var documentPeer: JavaScriptReplyProxy? = null

    init {
        require(origins.isNotEmpty()) { "Provide at least one exact HTTPS bridge origin" }
    }

    override fun bind(handler: suspend (method: String, args: JsonObject) -> JsonElement) {
        environment.checkUiThread()
        check(!closed && documentStartScript == null) { "Bridge is closed or already bound" }
        check(isSupported()) {
            "System WebView requires WEB_MESSAGE_LISTENER and DOCUMENT_START_SCRIPT"
        }
        WebViewCompat.addWebMessageListener(
            webView, listenerName, origins
        ) { _, message, sourceOrigin, isMainFrame, reply ->
            if (!closed && isMainFrame && readOrigin(sourceOrigin.toString()) in origins) {
                receive(message, reply, handler)
            }
        }
        try {
            // AndroidX injects the listener before this script in each new matching document.
            // The old document can still hold its proxy, so give each transport a unique name.
            documentStartScript = WebViewCompat.addDocumentStartJavaScript(
                webView,
                "if (window === window.top) window.JdcrNative = window.$listenerName;",
                origins
            )
        } catch (error: Exception) {
            environment.cleanup { WebViewCompat.removeWebMessageListener(webView, listenerName) }
            throw error
        }
    }

    override suspend fun awaitReady() {
        environment.checkUiThread()
        ready.await()
    }

    override suspend fun call(method: String, args: JsonObject): JsonElement {
        environment.checkUiThread()
        check(!closed) { "Bridge is closed" }
        require(method.isNotBlank() && method.length <= MAX_NAME)
        ready.await()
        val reply = checkNotNull(documentPeer) { "Bridge is closed" }
        check(outgoing.size < MAX_IN_FLIGHT) { "Too many pending JavaScript calls" }
        val id = (++nextId).toString()
        val result = CompletableDeferred<JsonElement>()
        outgoing[id] = result
        try {
            send(reply, packet("call", id) {
                put("method", method)
                put("args", args)
            })
            return result.await()
        } finally {
            outgoing.remove(id)
        }
    }

    override fun close() {
        environment.checkUiThread()
        if (closed) return
        closed = true
        documentPeer = null
        val error = IllegalStateException("Bridge is closed")
        ready.completeExceptionally(error)
        outgoing.values.toList().also { outgoing.clear() }.forEach {
            it.completeExceptionally(error)
        }
        scope.cancel()
        incoming.clear()
        val script = documentStartScript ?: return
        documentStartScript = null
        environment.cleanup { WebViewCompat.removeWebMessageListener(webView, listenerName) }
        environment.cleanup { script.remove() }
    }

    private fun receive(
        message: WebMessageCompat,
        reply: JavaScriptReplyProxy,
        handler: suspend (String, JsonObject) -> JsonElement
    ) {
        if (message.type != WebMessageCompat.TYPE_STRING) return
        val raw = message.data ?: return
        if (raw.length > MAX_MESSAGE_CHARS) return
        val frame = try {
            Json.parseToJsonElement(raw) as? JsonObject ?: return
        } catch (_: IllegalArgumentException) {
            return
        }
        val kind = frame.string("type")
        val peer = documentPeer
        if (kind == "hello") {
            if (peer != null && peer !== reply) return
            try {
                send(reply, packet("ready"))
                documentPeer = reply
                ready.complete(Unit)
            } catch (error: Exception) {
                environment.log(error)
            }
            return
        }
        // AndroidX provides one proxy per injected document object.
        if (peer !== reply) return
        val id = frame.string("id")?.takeIf { it.isNotBlank() && it.length <= MAX_NAME } ?: return
        when (kind) {
            "result" -> outgoing.remove(id)?.let { waiting ->
                val error = frame.string("error")
                if (error == null) waiting.complete(frame["value"] ?: JsonNull)
                else waiting.completeExceptionally(IllegalStateException("JavaScript call failed: $error"))
            }

            "call" -> {
                val method = frame.string("method")
                    ?.takeIf { it.isNotBlank() && it.length <= MAX_NAME } ?: return
                val args = frame["args"] as? JsonObject ?: return
                if (id in incoming) return
                if (incoming.size >= MAX_IN_FLIGHT) {
                    replyError(reply, id, "BUSY")
                    return
                }
                incoming.add(id)
                scope.launch {
                    try {
                        val result = withTimeout(NATIVE_CALL_TIMEOUT_MS) { handler(method, args) }
                        if (!closed) send(reply, packet("result", id) { put("value", result) })
                    } catch (_: CancellationException) {
                        if (!closed) replyError(reply, id, "CALL_CANCELLED")
                    } catch (error: Exception) {
                        environment.log(error)
                        if (!closed) replyError(reply, id, "NATIVE_CALL_FAILED")
                    } finally {
                        incoming.remove(id)
                    }
                }
            }
        }
    }

    private fun replyError(reply: JavaScriptReplyProxy, id: String, code: String) {
        environment.cleanup { send(reply, packet("result", id) { put("error", code) }) }
    }

    private fun send(reply: JavaScriptReplyProxy, frame: JsonObject) {
        val payload = frame.toString()
        require(payload.length <= MAX_MESSAGE_CHARS) { "Bridge message is too large" }
        reply.postMessage(payload)
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun packet(
        type: String,
        id: String? = null,
        fields: JsonObjectBuilder.() -> Unit = {}
    ) = buildJsonObject {
        put("type", type)
        if (id != null) put("id", id)
        fields()
    }

    companion object {
        private const val MAX_NAME = 128
        private const val MAX_MESSAGE_CHARS = 256 * 1024
        private const val MAX_IN_FLIGHT = 32
        private const val NATIVE_CALL_TIMEOUT_MS = 30_000L

        fun isSupported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

        private fun readOrigin(value: String): String? = runCatching { httpsOrigin(value) }.getOrNull()

        private fun httpsOrigin(value: String): String {
            val uri = URI.create(value)
            val host = uri.host?.lowercase()
            require(
                uri.scheme.equals("https", ignoreCase = true) && host != null &&
                    uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                    (uri.rawPath == "" || uri.rawPath == "/") &&
                    (uri.port == -1 || uri.port in 1..65535)
            ) { "Expected an exact HTTPS origin, such as https://example.com" }
            val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
            return "https://$host$port"
        }
    }
}
