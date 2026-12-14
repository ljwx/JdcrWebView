package com.jdcr.hybrid.document

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** 文档已经完成加载或建立通信后，WebView 未经显式 load 再次启动主文档。 */
class UnexpectedNavigationException internal constructor() :
    IllegalStateException("检测到新的主文档导航，原文档已失效")

class Document internal constructor(
    val request: PageRequest,
    private val dispatcher: CoroutineDispatcher
) {
    private val ready = CompletableDeferred<Unit>()
    private val ended = CompletableDeferred<Unit>()
    private var endCause: Throwable? = null

    suspend fun awaitReady() {
        withContext(dispatcher) {
            checkActive()
            ready.await()
            checkActive()
        }
    }

    internal fun markReady() {
        if (endCause != null) return
        ready.complete(Unit)
    }

    internal fun end(cause: Throwable) {
        if (endCause != null) return
        endCause = cause
        ended.complete(Unit)
        ready.completeExceptionally(cause)
    }

    /** 只观察这一轮的结束，取消观察不会影响文档。 */
    suspend fun awaitEnd(): Throwable {
        ended.await()
        return checkNotNull(endCause)
    }

    internal fun checkActive() {
        endCause?.let { throw it }
    }
}
