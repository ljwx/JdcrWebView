@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.jdcr.hybrid.browser

import com.jdcr.hybrid.ios.checkMain
import platform.Foundation.NSURLRequest
import platform.WebKit.WKWebView

/** 每个标签复用同一个 WKWebView，导航和新窗口策略交给宿主的委托。 */
fun createBrowserPage(): BrowserPage<WKWebView, NSURLRequest> {
    checkMain()
    return BrowserPage(
        view = WKWebView(),
        navigate = { view, request -> view.loadRequest(request) },
        refresh = { it.reload() },
        release = { view ->
            view.navigationDelegate = null
            view.UIDelegate = null
            view.stopLoading()
            view.pauseAllMediaPlaybackWithCompletionHandler(null)
        },
    )
}
