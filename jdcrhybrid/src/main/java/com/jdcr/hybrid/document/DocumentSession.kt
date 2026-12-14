package com.jdcr.hybrid.document

import com.jdcr.hybrid.bridge.BridgeProtocol
import com.jdcr.hybrid.bridge.JsCall
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.engine.NavigationListener
import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.exception.JsErrorCode
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.router.JsRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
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
    private val request: PageRequest,
    private val transport: JsTransport?,
    private val router: JsRouter,
    dispatcher: CoroutineDispatcher,
    private val currentLease: () -> HostLease?,
    private val onFailure: (DocumentSession, Throwable) -> Unit
) {
    val document = Document(request, dispatcher)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val pageFinished = CompletableDeferred<Unit>()
    private var closed = false
    private var ready = false
    private var activeCalls = 0
    private val latestCalls = mutableMapOf<String, Deferred<JsReply>>()
    private val navigationListener = object : NavigationListener {
        private var started = false

        override fun onPageStarted(url: String) {
            if (closed) return
            // 首次加载允许重定向。桥可能在 onPageFinished 前就已允许业务调用。
            if (pageFinished.isCompleted || (started && ready)) {
                onFailure(this@DocumentSession, UnexpectedNavigationException())
                return
            }
            started = true
        }

        override fun onPageFinished(url: String) {
            pageFinished.complete(Unit)
        }

        override fun onPageFailed(url: String, error: Throwable) {
            if (!closed) onFailure(this@DocumentSession, error)
        }
    }

    fun start(engine: WebEngine) {
        transport?.bind(::receiveJsCall)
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

    private fun receiveJsCall(call: JsCall) {
        if (closed) return
        if (activeCalls >= BridgeProtocol.MAX_CALLS) {
            call.reply?.invoke(JsReply.Failure(JsErrorCode.BRIDGE_BUSY))
            return
        }
        val lease = currentLease()
        activeCalls++
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                dispatch(call, lease)
            } catch (error: CancellationException) {
                ensureActive()
                JsReply.Failure(JsErrorCode.CALL_CANCELLED, "宿主已切换或操作取消")
            }
            ensureActive()
            if (!closed) {
                try {
                    call.reply?.invoke(result)
                } catch (error: Exception) {
                    onFailure(this@DocumentSession, error)
                }
            }
        }
        call.task = job
        job.invokeOnCompletion {
            activeCalls--
            call.task = null
        }
        job.start()
    }

    private suspend fun dispatch(call: JsCall, lease: HostLease?): JsReply {
        val method = call.method
        if (request.allowedMethods?.contains(method) == false) {
            return JsReply.Failure(JsErrorCode.METHOD_DENIED, method)
        }
        if (router.contains(method)) return router.dispatch(method, call.payload)
        if (lease == null || lease.isReleased) return JsReply.Failure(JsErrorCode.HOST_UNAVAILABLE)
        val hostRouter = lease.router ?: return router.dispatch(method, call.payload)
        return lease.duringBinding { hostRouter.dispatch(method, call.payload) }
    }

    suspend fun callJs(method: String, payload: JsonElement, key: String? = null): JsReply {
        val bridge = transport ?: return JsReply.Failure(JsErrorCode.JS_BRIDGE_DISABLED)
        currentCoroutineContext().ensureActive()
        // 先登记再启动，防止旧调用取消时同步重入，或桥同步回包。
        val call = scope.async(start = CoroutineStart.LAZY) {
            document.awaitReady()
            bridge.callJs(method, payload)
        }
        if (key != null) latestCalls.put(key, call)?.cancel()
        return try {
            val result = call.await()
            // 回包完成和调用方恢复之间仍可能发生换页或同 key 替换。
            if (closed || (key != null && latestCalls[key] !== call)) {
                throw CancellationException("文档或调用已被替换")
            }
            result
        } finally {
            if (key != null && latestCalls[key] === call) latestCalls.remove(key)
            call.cancel()
        }
    }

    fun emitEvent(name: String, payload: JsonElement): Boolean {
        if (closed || !ready) return false
        return transport?.emitEvent(name, payload) ?: false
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
