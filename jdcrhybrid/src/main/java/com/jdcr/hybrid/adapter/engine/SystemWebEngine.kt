package com.jdcr.hybrid.adapter.engine

import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.jdcr.hybrid.Hybrid
import java.net.URI
import java.util.Locale

/** A reusable System WebView with explicit main-document navigation. */
class SystemWebEngine(
    private val environment: Hybrid.Environment,
    context: Context,
    private val allowNavigation: (String) -> Boolean,
    createWebView: (MutableContextWrapper) -> WebView = { WebView(it) }
) : ContextBoundEngine(environment, context, createWebView) {

    /**
     * Used by the backend factory to bind the transport and configure UI callbacks.
     * Route document loading and lifecycle operations through the engine.
     */
    val webView: WebView
        get() = view as WebView

    private class Navigation(
        val url: String,
        val onFailure: (String) -> Unit,
        var onPageFinished: (() -> Unit)?,
        currentAddress: String
    ) {
        var expectedAddress = currentAddress
        val addresses = linkedSetOf(currentAddress)
        val pendingStarts = mutableListOf(currentAddress)
        val startedAddresses = linkedSetOf<String>()
        var committed = false

        fun expect(address: String) {
            expectedAddress = address
            addresses.add(address)
            pendingStarts.add(address)
        }
    }

    private var navigation: Navigation? = null
    private val supersededAddresses = linkedSetOf<String>()
    private var rendererGone = false
    private var resumed: Boolean? = null

    init {
        try {
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
            webView.webViewClient = DocumentClient()
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    private fun isAllowed(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.host.isNullOrEmpty() || uri.userInfo != null
        ) return false

        return try {
            allowNavigation(url)
        } catch (error: Exception) {
            environment.log(error)
            false
        }
    }

    override fun loadNative(url: String, onFailure: (String) -> Unit) {
        startNavigation(url, null, onFailure)
    }

    override fun loadNative(url: String, onPageFinished: () -> Unit, onFailure: (String) -> Unit) {
        startNavigation(url, onPageFinished, onFailure)
    }

    private fun startNavigation(url: String, onPageFinished: (() -> Unit)?, onFailure: (String) -> Unit) {
        require(isAllowed(url)) { "NAVIGATION_DENIED" }
        check(navigation == null) { "STOP_PREVIOUS_LOAD_FIRST" }

        val address = documentAddress(url)
        val current = webView.url
        // Chromium may otherwise handle a fragment-only load as an in-page navigation.
        val clearFirst = current != null && documentAddress(current) == address &&
            (Uri.parse(current).fragment != null || Uri.parse(url).fragment != null)
        val firstUrl = if (clearFirst) BLANK else url
        navigation = Navigation(url, onFailure, onPageFinished, documentAddress(firstUrl))
        webView.loadUrl(firstUrl)
    }

    override fun stopLoadingNative() {
        retireNavigation()
        if (!rendererGone) webView.stopLoading()
    }

    override fun setVisibleNative(visible: Boolean) {
        if (rendererGone || resumed == visible) return
        if (visible) webView.onResume() else webView.onPause()
        resumed = visible
    }

    override fun destroyNative() {
        retireNavigation()
        supersededAddresses.clear()
        if (!rendererGone) {
            environment.cleanup { webView.webViewClient = WebViewClient() }
            environment.cleanup { webView.stopLoading() }
        }
        webView.destroy()
    }

    private fun retireNavigation() {
        val previous = navigation ?: return
        navigation = null
        supersededAddresses.removeAll(previous.addresses)
        supersededAddresses.addAll(previous.addresses)
        while (supersededAddresses.size > MAX_SUPERSEDED_ADDRESSES) {
            supersededAddresses.remove(supersededAddresses.first())
        }
    }

    private fun failLoad(current: Navigation, reason: String) {
        if (navigation !== current) return
        retireNavigation()
        current.onFailure(reason)
    }

    private fun isFragmentChange(current: String?, requested: Uri): Boolean {
        if (current == null) return false
        val old = Uri.parse(current)
        return old.encodedFragment != requested.encodedFragment &&
            old.buildUpon().fragment(null).build() == requested.buildUpon().fragment(null).build()
    }

    private fun documentAddress(url: String): String {
        val uri = runCatching { URI(url).normalize() }.getOrNull() ?: return url
        val host = uri.host?.lowercase(Locale.ROOT) ?: return url
        val port = if (uri.port == -1 || (uri.scheme.equals("https", true) && uri.port == 443)) {
            ""
        } else {
            ":${uri.port}"
        }
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return "${uri.scheme.lowercase(Locale.ROOT)}://$host$port$path$query"
    }

    private inner class DocumentClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val url = request.url.toString()
            val current = navigation ?: return true
            if (current.committed && isFragmentChange(view.url, request.url)) return false

            // Some WebView versions dispatch onPageStarted only when the final URL commits.
            // The pending explicit load, rather than onPageStarted, opens the redirect window.
            if (current.committed || request.hasGesture() ||
                current.expectedAddress == BLANK || !request.isRedirect
            ) return true
            if (!isAllowed(url)) {
                failLoad(current, "NAVIGATION_DENIED")
                return true
            }

            current.expect(documentAddress(url))
            return false
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            val current = navigation ?: return
            val address = documentAddress(url)
            if (!current.committed && current.pendingStarts.remove(address)) {
                current.startedAddresses.add(address)
                return
            }
            // WebViewClient supplies URLs without a navigation ID. Discard a recognizable old
            // callback when the reported page has not replaced the active page.
            if ((!current.committed && current.startedAddresses.isEmpty() ||
                    documentAddress(view.url.orEmpty()) != address) &&
                address !in current.addresses && address in supersededAddresses
            ) return

            // POST and direct native WebView calls can bypass shouldOverrideUrlLoading.
            invalidate("DOCUMENT_REPLACED")
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            onMainDocumentCommitted(url)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            // This also arrives while the view is detached. The start check inside the helper
            // keeps same-document history updates from opening a new document.
            onMainDocumentCommitted(url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            // The blank interstitial can complete before the view is attached to a window.
            if (url == BLANK) {
                if (view.url == BLANK) onMainDocumentCommitted(url)
                return
            }

            val current = navigation ?: return
            val finish = current.onPageFinished ?: return
            val address = documentAddress(url)
            // A redirect chain can start at the original URL and finish at its allowed target.
            if (current.startedAddresses.isEmpty() || current.expectedAddress != address ||
                documentAddress(view.url.orEmpty()) != address
            ) return

            current.committed = true
            current.onPageFinished = null
            finish()
        }

        private fun onMainDocumentCommitted(url: String) {
            val current = navigation ?: return
            val address = documentAddress(url)
            if (address !in current.startedAddresses || address != current.expectedAddress) return
            if (address == BLANK) {
                current.pendingStarts.clear()
                current.startedAddresses.clear()
                current.expect(documentAddress(current.url))
                try {
                    webView.loadUrl(current.url)
                } catch (error: Exception) {
                    environment.log(error)
                    failLoad(current, "DOCUMENT_LOAD_FAILED")
                }
            } else {
                current.committed = true
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) reportLoadError(request, "DOCUMENT_LOAD_FAILED")
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse
        ) {
            if (request.isForMainFrame) reportLoadError(request, "DOCUMENT_HTTP_ERROR")
        }

        private fun reportLoadError(request: WebResourceRequest, reason: String) {
            val current = navigation ?: return
            val address = documentAddress(request.url.toString())
            if (address != current.expectedAddress) return
            if (address !in current.startedAddresses && address in supersededAddresses) return
            failLoad(current, reason)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            rendererGone = true
            invalidate("RENDERER_GONE")
            return true
        }
    }

    private companion object {
        const val BLANK = "about:blank"
        const val MAX_SUPERSEDED_ADDRESSES = 32
    }
}
