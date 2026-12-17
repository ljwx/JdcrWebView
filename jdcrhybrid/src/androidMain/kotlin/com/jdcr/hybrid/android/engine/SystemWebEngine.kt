package com.jdcr.hybrid.android.engine

import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.os.Looper
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import com.jdcr.hybrid.core.hybridResult
import com.jdcr.hybrid.engine.NavigationListener

class SystemWebEngine(
    context: Context,
    private val allowNavigation: (String) -> Boolean = { true },
    configurationSettings: WebSettings.() -> Unit = {}
) : AndroidWebEngine {
    internal var approvedMainPage: ((String) -> Boolean)? = null
    internal var resolveUrl: (String) -> String = { it }

    @Volatile
    internal var intercept: ((WebResourceRequest) -> WebResourceResponse?)? = null
    private var destroyed = false
    private var rendererGone = false
    private var active = true
    private var navigationListener: NavigationListener? = null
    private var invalidatedListener: (() -> Unit)? = null
    private var startedUrl: String? = null
    private var navigationFinished = false

    init {
        checkMainThread()
    }

    private val application = context.applicationContext
    private val wrapper = MutableContextWrapper(application)
    override val view = WebView(wrapper).apply {
        try {
            settings.configurationSettings()
            webViewClient = EngineWebViewClient()
        } catch (error: Throwable) {
            // 工厂此时还没有拿到引擎，只有这里能释放已经构造好的 View。
            hybridResult { destroy() }.onFailure(error::addSuppressed)
            throw error
        }
    }

    override fun bindHostContext(context: Context) {
        checkAvailable()
        wrapper.baseContext = context
    }

    override fun clearHostContext() {
        wrapper.baseContext = application
    }

    override fun loadUrl(
        url: String,
        listener: NavigationListener
    ) {
        checkAvailable()
        require(url.isNotBlank()) { "加载地址不能为空" }
        stopLoading()
        navigationListener = listener
        try {
            view.loadUrl(resolveUrl(url))
        } catch (error: Exception) {
            clearNavigation()
            throw error
        }
    }

    override fun stopLoading() {
        checkMainThread()
        clearNavigation()
        if (destroyed || rendererGone) return
        view.stopLoading()
    }

    override fun setActive(active: Boolean) {
        checkMainThread()
        if (destroyed || rendererGone || this.active == active) return
        if (active) {
            view.onResume()
        } else {
            view.onPause()
        }
        this.active = active
    }

    override fun setOnInvalidatedListener(listener: (() -> Unit)?) {
        checkMainThread()
        if (listener != null) {
            checkAvailable()
        }
        invalidatedListener = listener
    }

    override fun destroy() {
        checkMainThread()
        if (destroyed) return
        destroyed = true
        clearNavigation()
        invalidatedListener = null
        val parent = view.parent as? ViewGroup
        parent?.removeView(view)
        if (!rendererGone) {
            view.stopLoading()
            view.webViewClient = WebViewClient()
        }
        clearHostContext()
        view.destroy()
    }

    private fun clearNavigation() {
        navigationListener = null
        startedUrl = null
        navigationFinished = false
    }

    private fun checkAvailable() {
        checkMainThread()
        check(!destroyed) { "WebEngine已销毁" }
        check(!rendererGone) { "WebView 渲染进程已失效" }
    }

    private fun finishNavigation(url: String) {
        val listener = navigationListener ?: return
        if (navigationFinished || startedUrl != url) return
        // 保留开始事件的监听，直到 stopLoading 或显式换页。重载可能使用完全相同的 URL。
        navigationFinished = true
        listener.onPageFinished(url)
    }

    private fun failNavigation(
        url: String,
        error: Throwable
    ) {
        val listener = navigationListener ?: return
        if (navigationFinished || (startedUrl != null && startedUrl != url)) return
        clearNavigation()
        listener.onPageFailed(url, error)
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "WebEngine必须在Android主线程操作" }
    }

    private inner class EngineWebViewClient : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            return intercept?.invoke(request)
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            return !allowNavigation(request.url.toString())
        }

        override fun onPageStarted(
            view: WebView,
            url: String,
            favicon: Bitmap?
        ) {
            if (approvedMainPage?.invoke(url) == false) {
                invalidatedListener?.invoke()
                return
            }
            val listener = navigationListener ?: return
            startedUrl = url
            listener.onPageStarted(url)
        }

        override fun onPageFinished(
            view: WebView,
            url: String
        ) {
            finishNavigation(url)
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (!request.isForMainFrame) return
            failNavigation(
                url = request.url.toString(),
                error = IllegalStateException("WebView 加载失败，${error.errorCode}，${error.description}")
            )
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse
        ) {
            if (!request.isForMainFrame) return
            failNavigation(
                url = request.url.toString(),
                error = IllegalStateException("HTTP 请求失败，${errorResponse.statusCode}")
            )
        }

        @RequiresApi(26)
        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail
        ): Boolean {
            if (destroyed || rendererGone) return true
            rendererGone = true
            clearNavigation()
            val listener = invalidatedListener
            invalidatedListener = null
            try {
                listener?.invoke()
            } finally {
                destroy()
            }
            return true
        }
    }
}
