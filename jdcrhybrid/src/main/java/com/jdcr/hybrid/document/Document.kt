package com.jdcr.hybrid.document

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

class Document internal constructor(
    val request: PageRequest,
    private val dispatcher: CoroutineDispatcher
) {
    private val ready = CompletableDeferred<Unit>()
    private val ended = CompletableDeferred<Throwable>()

    suspend fun awaitReady() {
        withContext(dispatcher) {
            checkActive()
            ready.await()
            checkActive()
        }
    }

    internal fun markReady() {
        if (ended.isCompleted) return
        ready.complete(Unit)
    }

    internal fun end(cause: Throwable) {
        if (!ended.complete(cause)) return
        ready.completeExceptionally(cause)
    }

    /** 只观察这一轮的结束，取消观察不会影响文档。 */
    suspend fun awaitEnd(): Throwable = ended.await()

    private suspend fun checkActive() {
        if (ended.isCompleted) throw ended.await()
    }
}
