package com.jdcr.hybrid.adapter.engine

import android.content.Context
import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import com.jdcr.hybrid.Hybrid
import com.jdcr.hybrid.HybridHost
import com.jdcr.hybrid.WebEngine
import com.jdcr.hybrid.adapter.host.AndroidHost

/**
 * Owns one Android view for the life of a Hybrid instance.
 * A vendor engine supplies navigation, visibility and destruction.
 */
abstract class ContextBoundEngine(
    private val environment: Hybrid.Environment,
    context: Context,
    createView: (MutableContextWrapper) -> View
) : WebEngine {
    private val idleContext = context.applicationContext
    private val contextWrapper = MutableContextWrapper(idleContext)
    protected val view = createView(contextWrapper.also { environment.checkUiThread() })

    private var invalidationListener: ((String) -> Unit)? = null
    private var invalidationReason: String? = null
    private var closed = false

    private fun checkOpen() {
        environment.checkUiThread()
        check(!closed) { "ENGINE_CLOSED" }
    }

    final override fun attach(host: HybridHost) {
        checkOpen()
        val androidHost = host as? AndroidHost ?: error("ANDROID_HOST_REQUIRED")
        check(view.parent == null) { "VIEW_ALREADY_ATTACHED" }

        contextWrapper.baseContext = androidHost.context
        try {
            androidHost.container.addView(
                view,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        } catch (error: Exception) {
            contextWrapper.baseContext = idleContext
            throw error
        }
    }

    final override fun detach() {
        environment.checkUiThread()
        try {
            (view.parent as? ViewGroup)?.removeView(view)
        } finally {
            contextWrapper.baseContext = idleContext
        }
    }

    final override fun load(url: String, onFailure: (String) -> Unit) {
        checkOpen()
        loadNative(url, onFailure)
    }

    final override fun load(url: String, onPageFinished: () -> Unit, onFailure: (String) -> Unit) {
        checkOpen()
        loadNative(url, onPageFinished, onFailure)
    }

    final override fun stopLoading() {
        checkOpen()
        stopLoadingNative()
    }

    final override fun setVisible(visible: Boolean) {
        checkOpen()
        setVisibleNative(visible)
    }

    final override fun onInvalidated(listener: (String) -> Unit) {
        checkOpen()
        invalidationListener = listener
        invalidationReason?.let(listener)
    }

    /** Report fatal native failures on the UI thread. Hybrid drives final cleanup. */
    protected fun invalidate(reason: String) {
        environment.checkUiThread()
        if (closed || invalidationReason != null) return
        invalidationReason = reason
        invalidationListener?.invoke(reason)
    }

    final override fun close() {
        environment.checkUiThread()
        if (closed) return
        closed = true
        invalidationListener = null
        environment.cleanup { detach() }
        environment.cleanup { destroyNative() }
    }

    protected open fun loadNative(url: String, onFailure: (String) -> Unit) {
        loadNative(url, {}, onFailure)
    }

    /** Override to support native main-document completion for pages without a JS bridge. */
    protected open fun loadNative(url: String, onPageFinished: () -> Unit, onFailure: (String) -> Unit) {
        super<WebEngine>.load(url, onPageFinished, onFailure)
    }

    protected abstract fun stopLoadingNative()

    protected abstract fun setVisibleNative(visible: Boolean)

    protected abstract fun destroyNative()
}
