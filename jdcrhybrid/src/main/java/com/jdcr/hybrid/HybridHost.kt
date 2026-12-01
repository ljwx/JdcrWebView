package com.jdcr.hybrid

/** Marker for optional page capabilities defined by the application or a plugin. */
interface HostUi

/** Mount point and optional UI services. Hybrid drops this reference when its lease ends. */
interface HybridHost {
    val ui: HostUi? get() = null

    /** Registers page lifecycle callbacks and returns an idempotent unbind action. */
    fun bind(lease: HostLease): () -> Unit
}
