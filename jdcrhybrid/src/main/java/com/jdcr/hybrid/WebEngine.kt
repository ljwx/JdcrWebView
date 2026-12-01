package com.jdcr.hybrid

/** Platform container for a single view. Calls and callbacks run on the UI thread. */
interface WebEngine {
    fun attach(host: HybridHost)

    /** Remove the view and drop platform references to the host. */
    fun detach()

    /**
     * Starts a main-document navigation on this view. Report failures only to the callback for
     * the affected load. Host-driven load is the default boundary for document replacement.
     */
    fun load(url: String, onFailure: (String) -> Unit)

    /** Stop the previous navigation without destroying the view. */
    fun stopLoading()

    fun setVisible(visible: Boolean)

    /** Report a fatal platform failure requiring disposal of the engine. */
    fun onInvalidated(listener: (String) -> Unit)

    /** Idempotently release the platform resources. */
    fun close()
}
