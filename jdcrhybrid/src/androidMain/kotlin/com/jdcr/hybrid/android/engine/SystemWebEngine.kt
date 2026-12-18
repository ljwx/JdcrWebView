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
    private val navigation = MainFrameNavigation()
    private var invalidatedListener: (() -> Unit)? = null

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
        navigation.begin(listener)
        try {
            view.loadUrl(resolveUrl(url))
        } catch (error: Exception) {
            navigation.clear()
            throw error
        }
    }

    override fun stopLoading() {
        checkMainThread()
        navigation.clear()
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
        navigation.clear()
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

    private fun checkAvailable() {
        checkMainThread()
        check(!destroyed) { "WebEngine已销毁" }
        check(!rendererGone) { "WebView 渲染进程已失效" }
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
            navigation.start(url)
        }

        override fun onPageFinished(
            view: WebView,
            url: String
        ) {
            navigation.finish(url)
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (!request.isForMainFrame) return
            navigation.fail(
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
            navigation.fail(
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
            navigation.clear()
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
