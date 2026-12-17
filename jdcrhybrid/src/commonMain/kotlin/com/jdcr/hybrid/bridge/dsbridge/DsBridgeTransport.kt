package com.jdcr.hybrid.bridge.dsbridge

import kotlin.concurrent.Volatile
import com.jdcr.hybrid.bridge.BridgeProtocol
import com.jdcr.hybrid.bridge.JsCall
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.core.bestEffort
import com.jdcr.hybrid.core.hybridResult
import com.jdcr.hybrid.exception.JsErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/** DSBridge 自己负责回包关联。这里仅负责当前文档的生命周期，不依赖 DSBridge 二进制库。 */
class DsBridgeTransport(
    private val port: DsBridgePort,
    private val timeoutMs: Long = 15_000
) : JsTransport {
    private val ready = CompletableDeferred<Unit>()
    private val pending = mutableSetOf<CompletableDeferred<JsReply>>()
    private var unbind: (() -> Unit)? = null
    private var bound = false
    @Volatile
    private var closed = false

    init {
        require(timeoutMs > 0)
    }

    override fun bind(onCall: (JsCall) -> Unit) {
        check(!bound && !closed)
        bound = true
        val cleanup = port.bind({ result ->
            if (!closed) result.fold(ready::complete, ready::completeExceptionally)
        }) incoming@{ call ->
            if (closed) return@incoming
            val reply = call.reply
            if (reply == null) {
                onCall(call)
            } else {
                var replied = false
                onCall(JsCall(call.method, call.payload) { value ->
                    if (!closed && !replied) {
                        replied = true
                        reply(value)
                    }
                })
            }
        }
        if (closed) cleanup() else unbind = cleanup
    }

    override suspend fun awaitBridgeReady() {
        check(bound && !closed)
        ready.await()
        check(!closed)
    }

    override suspend fun callJs(method: String, payload: JsonElement): JsReply {
        if (!BridgeProtocol.validName(method)) return JsReply.Failure(JsErrorCode.INVALID_METHOD)
        if (closed || !bound || ready.isCancelled) return JsReply.Failure(JsErrorCode.BRIDGE_UNAVAILABLE)
        return withTimeoutOrNull(timeoutMs) {
            awaitBridgeReady()
            if (pending.size >= BridgeProtocol.MAX_CALLS) return@withTimeoutOrNull JsReply.Failure(JsErrorCode.BRIDGE_BUSY)
            val result = CompletableDeferred<JsReply>()
            pending.add(result)
            var cleanup: (() -> Unit)? = null
            try {
                cleanup = port.callHandler(method, payload) { result.complete(it) }
                result.await()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                JsReply.Failure(JsErrorCode.SEND_FAILED)
            } finally {
                pending.remove(result)
                result.cancel()
                bestEffort("移除 DSBridge 请求回调") { cleanup?.invoke() }
            }
        } ?: JsReply.Failure(JsErrorCode.METHOD_REPLY_TIMEOUT)
    }

    override fun emitEvent(name: String, payload: JsonElement): Boolean {
        if (closed || !ready.isCompleted || ready.isCancelled || !BridgeProtocol.validName(name)) return false
        return hybridResult { port.emitEvent(name, payload) }.getOrDefault(false)
    }

    override fun close() {
        if (closed) return
        closed = true
        ready.cancel()
        pending.toList().forEach { it.cancel() }
        pending.clear()
        val cleanup = unbind
        unbind = null
        cleanup?.invoke()
    }
}
