package com.jdcr.hybrid

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.jdcr.hybrid.adapter.androidEnvironment
import com.jdcr.hybrid.adapter.engine.ContextBoundEngine

/** 搜索页使用主文档加载完成信号；自定义引擎处理站点重定向和搜索结果跳转。 */
internal class DemoPages(
    context: Context,
    onRendererGone: () -> Unit
) {
    private val env = androidEnvironment()
    private val engine = SearchEngine(env, context, onRendererGone)
    val hybrid = Hybrid(env, Hybrid.Backend(engine), allowUrl = {
        it == BAIDU.url || it == BING.url
    })

    companion object {
        val BAIDU = Hybrid.PageRequest("https://www.baidu.com/", startupTimeoutMs = 30_000, bridgeEnabled = false)
        val BING = Hybrid.PageRequest("https://www.bing.com/", startupTimeoutMs = 30_000, bridgeEnabled = false)
    }
}

private class SearchEngine(
    env: Hybrid.Environment,
    context: Context,
    private val onRendererGone: () -> Unit
) : ContextBoundEngine(env, context, ::WebView) {
    private val browser = view as WebView
    private var activeClient: WebViewClient? = null

    init {
        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
    }

    override fun loadNative(url: String, onPageFinished: () -> Unit, onFailure: (String) -> Unit) {
        Log.d("SearchDemo", "load webView=" + System.identityHashCode(browser) + " url=" + url)
        val domain = if (url == DemoPages.BAIDU.url) "baidu.com" else "bing.com"
        fun belongsToSite(value: String): Boolean {
            val uri = Uri.parse(value)
            val host = uri.host ?: return false
            return uri.scheme == "https" && (host == domain || host.endsWith(".$domain"))
        }
        val client = object : WebViewClient() {
            private var ready = false

            private fun fail(address: String, reason: String) {
                if (activeClient !== this || ready || !belongsToSite(address)) return
                activeClient = null
                onFailure(reason)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                if (activeClient !== this) return true
                // 首次加载允许本站的移动版及地区跳转。搜索结果中的 HTTPS 链接可正常浏览。
                return if (ready) request.url.scheme != "https"
                else !belongsToSite(request.url.toString())
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (activeClient === this && !ready && url == view.url && belongsToSite(url)) {
                    ready = true
                    onPageFinished()
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail(request.url.toString(), error.description.toString())
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) fail(request.url.toString(), "HTTP ${response.statusCode}")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                invalidate("RENDERER_GONE")
                onRendererGone()
                return true
            }
        }
        activeClient = client
        browser.webViewClient = client
        browser.loadUrl(url)
    }

    override fun stopLoadingNative() {
        activeClient = null
        browser.stopLoading()
    }

    override fun setVisibleNative(visible: Boolean) {
        if (visible) browser.onResume() else browser.onPause()
    }

    override fun destroyNative() {
        activeClient = null
        browser.destroy()
    }
}
