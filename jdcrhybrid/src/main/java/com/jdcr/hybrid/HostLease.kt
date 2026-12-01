package com.jdcr.hybrid

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** One host attachment. A lease can span multiple document loads. */
class HostLease internal constructor(
    owner: Hybrid,
    host: HybridHost,
    private val environment: Hybrid.Environment
) {
    private var owner: Hybrid? = owner

    internal var host: HybridHost? = host
        private set

    internal val job = SupervisorJob()
    internal val scope = CoroutineScope(job + environment.uiDispatcher)

    internal var binding: (() -> Unit)? = null
    internal var closing = false
    internal var visible = false

    /** Read on the UI thread. */
    val isActive: Boolean
        get() {
            environment.checkUiThread()
            return owner?.owns(this) == true
        }

    /** Call on the UI thread. */
    fun setVisible(visible: Boolean) {
        environment.checkUiThread()
        owner?.setVisible(this, visible)
    }

    /** Waits for the document that is current when the call enters the UI dispatcher. */
    suspend fun awaitReady(timeoutMs: Long = 20_000) {
        withContext(environment.uiDispatcher) { requireOwner().awaitReady(this@HostLease, timeoutMs) }
    }

    /** The call ends if either the current attachment or the selected document ends. */
    suspend fun callJs(
        method: String,
        args: JsonObject = JsonObject(emptyMap()),
        timeoutMs: Long = 30_000
    ): JsonElement = withContext(environment.uiDispatcher) {
        requireOwner().callJs(this@HostLease, method, args, timeoutMs)
    }

    /** Unmounts this host on the UI thread. The Hybrid retains the view and document. */
    fun close() {
        environment.checkUiThread()
        owner?.release(this)
    }

    internal fun clearOwner() {
        owner = null
        host = null
        binding = null
    }

    private fun requireOwner(): Hybrid = owner ?: error("STALE_LEASE")
}
