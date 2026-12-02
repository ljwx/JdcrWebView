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

    /**
     * Loads a page without a JS bridge. Signal completion once the requested main document
     * (or its accepted redirect) finishes. Ignore callbacks for stopped or failed loads.
     * Engines that only support bridge-driven readiness can keep the default implementation.
     */
    fun load(url: String, onPageFinished: () -> Unit, onFailure: (String) -> Unit) {
        throw UnsupportedOperationException("PAGE_FINISH_UNSUPPORTED")
    }

    /** Stop the previous navigation without destroying the view. */
    fun stopLoading()

    fun setVisible(visible: Boolean)

    /** Report a fatal platform failure requiring disposal of the engine. */
    fun onInvalidated(listener: (String) -> Unit)

    /** Idempotently release the platform resources. */
    fun close()
}
