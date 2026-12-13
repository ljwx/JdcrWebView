package com.jdcr.hybrid.android.bridge

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.annotation.MainThread
import com.jdcr.hybrid.bridge.JsCall
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.exception.JsErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import java.util.UUID

@MainThread
class JsInterfaceTransport(
    private val webView: WebView,
    private val timeoutMs: Long = 15_000L
) : JsTransport {
    companion object {
        private const val NAMESPACE = "JdcrInterface"
        private const val MAX_MESSAGE_LENGTH = 256 * 1024
        private const val MAX_PENDING_COUNT = 32
        private const val MAX_NAME_LENGTH = 128
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionId = UUID.randomUUID().toString()
    private val bridgeReady = CompletableDeferred<Unit>()
    private val pending = mutableMapOf<String, CompletableDeferred<JsReply>>()
    private var listener: ((JsCall) -> Unit)? = null
    private var nextRequestId = 0L
    private var closed = false

    init {
        checkMainThread()
        require(timeoutMs > 0) { "JS 调用超时必须大于 0" }
    }

    override fun bind(onCall: (JsCall) -> Unit) {
        checkMainThread()
        check(!closed && listener == null) { "Transport 已关闭或已经绑定" }
        val endpoint = Endpoint(sessionId) { raw -> mainHandler.post { receive(raw) } }
        webView.addJavascriptInterface(endpoint, NAMESPACE)
        listener = onCall
    }

    override suspend fun awaitBridgeReady() {
        checkMainThread()
        check(!closed && listener != null) { "Transport 尚未绑定或已关闭" }
        bridgeReady.await()
        check(!closed) { "Transport 已关闭" }
    }

    override suspend fun callJs(
        method: String,
        payload: JsonElement
    ): JsReply {
        checkMainThread()
        check(!closed) {
            "Transport 已关闭"
        }
        require(
            method.isNotBlank() &&
                    method.length <= MAX_NAME_LENGTH
        ) {
            "JS方法名不合法"
        }
        return withTimeoutOrNull(timeoutMs) {
            awaitBridgeReady()
            if (pending.size >= MAX_PENDING_COUNT) {
                return@withTimeoutOrNull JsReply.Failure(
                    code = "BRIDGE_BUSY",
                    message = "等待中的JS请求过多"
                )
            }
            val id = "native-${++nextRequestId}"
            val result = CompletableDeferred<JsReply>()
            pending[id] = result
            try {
                val message = buildJsonObject {
                    put("type", "call")
                    put("id", id)
                    put("method", method)
                    put("args", payload)
                }
                send(message)
                result.await()
            } finally {
                pending.remove(id)
            }
        } ?: JsReply.Failure(
            code = JsErrorCode.METHOD_REPLY_TIMEOUT,
            message = "等待网页调用结果超时"
        )
    }

    override fun emitEvent(
        name: String,
        payload: JsonElement
    ): Boolean {
        checkMainThread()
        require(
            name.isNotBlank() &&
                    name.length <= MAX_NAME_LENGTH
        ) {
            "事件名称不合法"
        }
        if (closed || !bridgeReady.isCompleted) {
            return false
        }
        val message = buildJsonObject {
            put("type", "event")
            put("name", name)
            put("value", payload)
        }
        send(message)
        return true
    }

    override fun close() {
        checkMainThread()
        if (closed) return
        closed = true
        val wasBound = listener != null
        listener = null
        val cause = CancellationException("JS通信会话已关闭")
        val waiting = pending.values.toList()
        pending.clear()
        bridgeReady.cancel(cause)
        waiting.forEach { result ->
            result.cancel(cause)
        }
        if (wasBound) {
            webView.removeJavascriptInterface(NAMESPACE)
        }
    }

    /**
     * 接收网页发送的原始消息。
     *
     * 此时已经切换到主线程。
     */
    private fun receive(raw: String) {
        if (closed || listener == null) return
        if (raw.length > MAX_MESSAGE_LENGTH) return
        val message = try {
            Json.parseToJsonElement(raw) as? JsonObject ?: return
        } catch (_: IllegalArgumentException) {
            return
        }
        val type = message.string("type") ?: return
        if (type == "hello") {
            handleHello()
            return
        }
        if (!bridgeReady.isCompleted) return
        when (type) {
            "call" -> handleCall(message)
            "notify" -> handleNotify(message)
            "result" -> handleResult(message)
        }
    }

    /** 网页发起通信握手。 */
    private fun handleHello() {
        val message = buildJsonObject {
            put("type", "ready")
        }
        send(message)
        bridgeReady.complete(Unit)
    }

    /** 网页请求调用原生方法。 */
    private fun handleCall(message: JsonObject) {
        val dispatch = listener ?: return
        val id = message.string("id") ?: return
        val method = message.string("method") ?: return
        val payload = message["args"] ?: JsonNull
        var replied = false
        val call = JsCall(
            method = method,
            payload = payload,
            reply = { result ->
                mainHandler.post {
                    if (!closed && !replied) {
                        replied = true
                        sendReply(id, result)
                    }
                }
            }
        )
        dispatch(call)
    }

    /** 网页向原生发送单向通知。 */
    private fun handleNotify(message: JsonObject) {
        val dispatch = listener ?: return
        val method = message.string("method") ?: return
        val payload = message["args"] ?: JsonNull
        dispatch(JsCall(method, payload))
    }

    /** 接收网页对原生请求的回复。 */
    private fun handleResult(message: JsonObject) {
        val id = message.string("id") ?: return
        val result = pending.remove(id) ?: return
        val error = message.string("error")
        if ("error" in message && message["error"] != JsonNull && error == null) {
            result.complete(JsReply.Failure("INVALID_JS_RESULT"))
            return
        }
        val reply = if (error != null) {
            JsReply.Failure(
                code = error,
                message = message.string("message")
            )
        } else {
            JsReply.Success(value = message["value"] ?: JsonNull)
        }
        result.complete(reply)
    }

    /** 原生向网页回复业务执行结果。 */
    private fun sendReply(
        id: String,
        reply: JsReply
    ) {
        val message = buildJsonObject {
            put("type", "result")
            put("id", id)
            when (reply) {
                is JsReply.Success -> {
                    put("value", reply.value)
                }

                is JsReply.Failure -> {
                    put("error", reply.code)
                    reply.message?.let {
                        put("message", it)
                    }
                }
            }
        }
        if (message.toString().length > MAX_MESSAGE_LENGTH) {
            send(
                buildJsonObject {
                    put("type", "result")
                    put("id", id)
                    put("error", "REPLY_TOO_LARGE")
                }
            )
            return
        }
        send(message)
    }

    /** 将消息提交给网页的通信入口。 */
    private fun send(message: JsonObject) {
        checkMainThread()
        check(!closed) {
            "Transport 已关闭"
        }
        val raw = message.toString()
        require(raw.length <= MAX_MESSAGE_LENGTH) {
            "JS消息过大"
        }
        val json = JSONObject.quote(raw)
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        val script = """
            (function() {
                var port = window.JdcrNative;
                if (port && port.sessionId === '$sessionId' && typeof port.onmessage === 'function') {
                    port.onmessage({data: $json});
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    /** 读取协议中的字符串字段。 */
    private fun JsonObject.string(key: String): String? {
        val value = this[key] as? JsonPrimitive ?: return null
        return value.content.takeIf {
            value.isString &&
                    it.isNotBlank() &&
                    it.length <= MAX_NAME_LENGTH
        }
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "JsInterfaceTransport 必须在主线程操作"
        }
    }

    /** 暴露给 JavaScript 的原生对象。 */
    class Endpoint(
        private val id: String,
        private val onMessage: (String) -> Unit
    ) {
        @JavascriptInterface
        fun sessionId(): String = id

        @JavascriptInterface
        fun postMessage(raw: String?) {
            if (raw == null) return
            if (raw.length > MAX_MESSAGE_LENGTH) return
            onMessage(raw)
        }
    }
}
