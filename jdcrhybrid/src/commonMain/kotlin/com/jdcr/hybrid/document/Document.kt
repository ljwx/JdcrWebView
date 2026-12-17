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
    private val ended = CompletableDeferred<Throwable>()
    private var endCause: Throwable? = null

    /** 就绪返回 true。加载失败、被替换或销毁返回 false，等待者自身的取消仍传播。 */
    suspend fun awaitReady(): Boolean = withContext(dispatcher) {
        ready.await()
        endCause == null
    }

    internal fun markReady() {
        if (endCause != null) return
        ready.complete(Unit)
    }

    internal fun end(cause: Throwable) {
        if (endCause != null) return
        endCause = cause
        ended.complete(cause)
        ready.complete(Unit)
    }

    /** 只观察这一轮的结束，取消观察不会影响文档。 */
    suspend fun awaitEnd(): Throwable = ended.await()

    internal fun checkActive() {
        endCause?.let { throw it }
    }
}
