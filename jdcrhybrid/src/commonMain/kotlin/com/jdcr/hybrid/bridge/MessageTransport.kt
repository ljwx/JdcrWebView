package com.jdcr.hybrid.bridge

import com.jdcr.hybrid.exception.JsErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 每个文档创建一次。只管理协议与请求，通道负责平台 API，路由交给 DocumentSession。 */
internal class MessageTransport(
    private val channel: BridgeChannel,
    private val session: String,
    private val timeoutMs: Long
) : JsTransport {
    private val ready = CompletableDeferred<Unit>()
    private val outgoing = mutableMapOf<String, CompletableDeferred<JsReply>>()
    private val incoming = mutableMapOf<String, JsCall>()
    private var listener: ((JsCall) -> Unit)? = null
    private var closed = false
    private var peerClosed = false
    private var sequence = 0L
    private var lastReceived = 0L

    init {
        require(timeoutMs > 0 && BridgeProtocol.validName(session))
    }

    override fun bind(onCall: (JsCall) -> Unit) {
        check(!closed && listener == null) { "通信通道已关闭或已绑定" }
        listener = onCall
        try {
            channel.bind(::receive)
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    override suspend fun awaitBridgeReady() {
        check(!closed && listener != null) { "通信通道不可用" }
        ready.await()
        check(!closed) { "通信通道已关闭" }
    }

    override suspend fun callJs(method: String, payload: JsonElement): JsReply {
        if (!BridgeProtocol.validName(method)) return JsReply.Failure(JsErrorCode.INVALID_METHOD)
        if (peerClosed) return JsReply.Failure(JsErrorCode.BRIDGE_CLOSED)
        if (closed || listener == null || ready.isCancelled) return JsReply.Failure(JsErrorCode.BRIDGE_UNAVAILABLE)
        return withTimeoutOrNull(timeoutMs) {
            awaitBridgeReady()
            if (outgoing.size >= BridgeProtocol.MAX_CALLS) {
                return@withTimeoutOrNull JsReply.Failure(JsErrorCode.BRIDGE_BUSY)
            }
            val id = "native-${++sequence}"
            val raw = BridgeProtocol.encode(session, "call", buildJsonObject {
                put("id", id)
                put("method", method)
                put("args", payload)
            }) ?: return@withTimeoutOrNull JsReply.Failure(JsErrorCode.MESSAGE_TOO_LARGE)
            val result = CompletableDeferred<JsReply>()
            outgoing[id] = result
            var sent = false
            try {
                sent = send(raw)
                if (sent) result.await() else JsReply.Failure(JsErrorCode.SEND_FAILED)
            } finally {
                if (outgoing.remove(id) != null && sent && !closed) {
                    send(
                        BridgeProtocol.encode(
                            session,
                            "cancel",
                            buildJsonObject { put("id", id) })
                    )
                }
            }
        } ?: JsReply.Failure(JsErrorCode.METHOD_REPLY_TIMEOUT, "等待网页回包超时")
    }

    override fun emitEvent(name: String, payload: JsonElement): Boolean {
        if (closed || !ready.isCompleted || ready.isCancelled || !BridgeProtocol.validName(name)) return false
        return send(BridgeProtocol.encode(session, "event", buildJsonObject {
            put("name", name)
            put("value", payload)
        }))
    }

    private fun receive(raw: String) {
        if (closed) return
        val frame = BridgeProtocol.decode(raw) ?: return
        val type = frame.text("type") ?: return
        if (type == "hello") {
            if (send(BridgeProtocol.encode(session, "ready", emptyMap()))) {
                ready.complete(Unit)
            } else {
                ready.completeExceptionally(IllegalStateException("发送握手响应失败"))
            }
            return
        }
        if (ready.isCancelled || !ready.isCompleted || frame.text("session") != session) return
        val id = frame.text("id")
        when (type) {
            "call" -> if (id != null) receiveRequest(id, frame)
            "notify" -> {
                val method = frame.text("method") ?: return
                listener?.invoke(JsCall(method, frame["args"] ?: JsonNull))
            }

            "result" -> outgoing.remove(id)?.complete(BridgeProtocol.reply(frame))
            "cancel" -> incoming.remove(id)?.task?.cancel()
            "close" -> {
                peerClosed = true
                close()
            }
        }
    }

    private fun receiveRequest(id: String, frame: JsonObject) {
        val number = id.toLongOrNull() ?: return
        if (number <= lastReceived || number.toString() != id) return
        lastReceived = number
        val method = frame.text("method") ?: return respond(id, JsReply.Failure(JsErrorCode.INVALID_METHOD))
        if (incoming.size >= BridgeProtocol.MAX_CALLS) {
            return respond(id, JsReply.Failure(JsErrorCode.BRIDGE_BUSY))
        }
        val call = JsCall(method, frame["args"] ?: JsonNull) { result ->
            if (incoming.remove(id) != null && !closed) respond(id, result)
        }
        incoming[id] = call
        listener?.invoke(call)
    }

    private fun respond(id: String, reply: JsReply) {
        val frame = BridgeProtocol.result(id, reply)
        send(
            BridgeProtocol.encode(session, "result", frame)
                ?: BridgeProtocol.encode(
                    session,
                    "result",
                    BridgeProtocol.result(id, JsReply.Failure(JsErrorCode.REPLY_TOO_LARGE))
                )
        )
    }

    private fun send(raw: String?): Boolean {
        if (closed || raw == null) return false
        return try {
            channel.send(raw)
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        listener = null
        val cause = CancellationException("通信会话已结束")
        ready.cancel(cause)
        val waiting = outgoing.values.toList()
        outgoing.clear()
        // 网页主动关闭需要给原生调用者明确的结果，原生销毁仍按协程取消处理。
        waiting.forEach {
            if (peerClosed) it.complete(JsReply.Failure(JsErrorCode.BRIDGE_CLOSED)) else it.cancel(cause)
        }
        val running = incoming.values.toList()
        incoming.clear()
        running.forEach { it.task?.cancel(cause) }
        channel.close()
    }
}
