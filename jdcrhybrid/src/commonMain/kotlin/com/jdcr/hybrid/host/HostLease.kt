package com.jdcr.hybrid.host

import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.core.bestEffort
import com.jdcr.hybrid.exception.JsErrorCode
import com.jdcr.hybrid.router.JsRouter
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** 只代表这一次挂载。过期租约不能操作新宿主。 */
class HostLease internal constructor(
    private var owner: JdcrHybrid?,
    private var host: HybridHost?
) {
    private var unbind: (() -> Unit)? = null
    private val calls = mutableSetOf<Job>()
    val isReleased: Boolean get() = owner == null
    internal val router: JsRouter? get() = host?.router

    internal fun matches(target: HybridHost) = host?.isSameTarget(target) == true

    internal fun setBinding(binding: () -> Unit) {
        if (isReleased) binding() else unbind = binding
    }

    fun setActive(active: Boolean) = bestEffort("调整宿主活跃状态") {
        owner?.setActive(this, active)
    }

    suspend fun callJs(method: String, payload: JsonElement = JsonNull): JsReply {
        return owner?.callJs(this, method, payload) ?: JsReply.Failure(JsErrorCode.HOST_UNAVAILABLE)
    }

    internal suspend fun duringBinding(block: suspend () -> JsReply): JsReply = coroutineScope {
        if (isReleased) return@coroutineScope JsReply.Failure(JsErrorCode.HOST_UNAVAILABLE)
        val job = coroutineContext.job
        calls.add(job)
        try {
            block()
        } finally {
            calls.remove(job)
        }
    }

    fun release() = bestEffort("释放宿主") {
        owner?.releaseLease(this)
    }

    internal fun close() {
        if (isReleased) return
        val previous = unbind
        owner = null
        host = null
        unbind = null
        calls.toList().forEach { it.cancel() }
        calls.clear()
        previous?.invoke()
    }
}
