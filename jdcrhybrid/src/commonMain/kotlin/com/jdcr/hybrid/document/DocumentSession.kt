package com.jdcr.hybrid.document

import com.jdcr.hybrid.bridge.BridgeProtocol
import com.jdcr.hybrid.bridge.JsCall
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.core.OwnerThread
import com.jdcr.hybrid.core.hybridResult
import com.jdcr.hybrid.engine.NavigationListener
import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.exception.JsErrorCode
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.router.JsRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/** 每轮加载独立拥有启动时限、桥、监听器及调用任务。 */
internal class DocumentSession(
    val document: Document,
    private val transport: JsTransport?,
    private val router: JsRouter,
    private val thread: OwnerThread,
    private val currentLease: () -> HostLease?,
    private val onFailure: (DocumentSession, Throwable) -> Unit
) {
    private val request = document.request
    private val scope = CoroutineScope(SupervisorJob() + thread.dispatcher)
    private val pageFinished = CompletableDeferred<Unit>()
    private var closed = false
    private var ready = false
    private var activeCalls = 0
    private var unkeyedCalls = 0
    private val latestCalls = mutableMapOf<String, Deferred<JsReply>>()
    private val navigationListener = object : NavigationListener {
        private var started = false

        override fun onPageStarted(url: String) = thread.dispatch {
            if (closed) return@dispatch
            // 首次加载允许重定向。桥可能在 onPageFinished 前就已允许业务调用。
            if (pageFinished.isCompleted || (started && ready)) {
                onFailure(this@DocumentSession, UnexpectedNavigationException())
                return@dispatch
            }
            started = true
        }

        override fun onPageFinished(url: String) = thread.dispatch {
            if (!closed) pageFinished.complete(Unit)
        }

        override fun onPageFailed(url: String, error: Throwable) = thread.dispatch {
            if (!closed) onFailure(this@DocumentSession, error)
        }
    }

    fun start(engine: WebEngine) {
        transport?.bind { call ->
            // 固定收到消息时的租约，排队期间换宿主不能把旧调用转交新宿主。
            val lease = currentLease()
            thread.dispatch { receiveJsCall(call, lease) }
        }
        if (closed) return
        engine.loadUrl(request.url, navigationListener)
        if (closed) return
        scope.launch {
            try {
                val completed = withTimeoutOrNull(request.startupTimeoutMs) {
                    if (transport == null) pageFinished.await() else transport.awaitBridgeReady()
                    true
                }
                ensureActive()
                check(completed == true) { "网页启动超时" }
                ready = true
                document.markReady()
            } catch (error: Exception) {
                if (!closed) onFailure(this@DocumentSession, error)
            }
        }
    }

    private fun receiveJsCall(call: JsCall, lease: HostLease?) {
        if (closed) return
        if (activeCalls >= BridgeProtocol.MAX_CALLS) {
            reply(call, JsReply.Failure(JsErrorCode.BRIDGE_BUSY))
            return
        }
        activeCalls++
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                dispatch(call, lease)
            } catch (error: CancellationException) {
                ensureActive()
                JsReply.Failure(JsErrorCode.CALL_CANCELLED, "宿主已切换或操作取消")
            }
            ensureActive()
            if (!closed) reply(call, result)
        }
        call.task = job
        job.invokeOnCompletion {
            activeCalls--
            call.task = null
        }
        job.start()
    }

    private fun reply(call: JsCall, result: JsReply) {
        hybridResult { call.reply?.invoke(result) }.onFailure { onFailure(this, it) }
    }

    private suspend fun dispatch(call: JsCall, lease: HostLease?): JsReply {
        val method = call.method
        if (request.allowedMethods?.contains(method) == false) {
            return JsReply.Failure(JsErrorCode.METHOD_DENIED, method)
        }
        if (router.contains(method)) return router.dispatch(method, call.payload)
        if (lease == null || lease.isReleased) return JsReply.Failure(JsErrorCode.HOST_UNAVAILABLE)
        val hostRouter = hybridResult { lease.router }
            .getOrElse { return JsReply.Failure(JsErrorCode.INNER_EXCEPTION) }
            ?: return router.dispatch(method, call.payload)
        return lease.duringBinding { hostRouter.dispatch(method, call.payload) }
    }

    suspend fun callJs(method: String, payload: JsonElement, key: String? = null): JsReply {
        if (!BridgeProtocol.validName(method)) return JsReply.Failure(JsErrorCode.INVALID_METHOD)
        val bridge = transport ?: return JsReply.Failure(JsErrorCode.JS_BRIDGE_DISABLED)
        currentCoroutineContext().ensureActive()
        // 等待握手也占配额。同一 key 的替换只占一个名额。
        if (unkeyedCalls + latestCalls.size >= BridgeProtocol.MAX_CALLS && (key == null || key !in latestCalls)) {
            return JsReply.Failure(JsErrorCode.BRIDGE_BUSY)
        }
        // 先登记再启动，防止旧调用取消时同步重入，或桥同步回包。
        val call = scope.async(start = CoroutineStart.LAZY) {
            if (!document.awaitReady()) return@async JsReply.Failure(JsErrorCode.NO_DOCUMENT)
            hybridResult { bridge.callJs(method, payload) }.getOrElse { JsReply.Failure(JsErrorCode.SEND_FAILED) }
        }
        if (key == null) unkeyedCalls++ else latestCalls.put(key, call)?.cancel()
        return try {
            val result = call.await()
            // 回包完成和调用方恢复之间仍可能发生换页或同 key 替换。
            if (closed || (key != null && latestCalls[key] !== call)) {
                throw CancellationException("文档或调用已被替换")
            }
            result
        } finally {
            if (key == null) unkeyedCalls-- else if (latestCalls[key] === call) latestCalls.remove(key)
            call.cancel()
        }
    }

    fun emitEvent(name: String, payload: JsonElement): Boolean {
        if (closed || !ready || !BridgeProtocol.validName(name)) return false
        return hybridResult { transport?.emitEvent(name, payload) == true }.getOrDefault(false)
    }

    fun close(cause: Throwable) {
        if (closed) return
        closed = true
        scope.cancel()
        pageFinished.cancel()
        try {
            transport?.close()
        } finally {
            document.end(cause)
        }
    }
}
