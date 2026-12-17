package com.jdcr.hybrid.browser

import android.content.Context
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import com.jdcr.hybrid.core.bestEffort

/** 使用调用方给定的 Context 创建原生 WebView，保留系统设置和宿主的回调配置权。 */
fun createBrowserPage(context: Context): BrowserPage<WebView, String> {
    check(Looper.myLooper() == Looper.getMainLooper()) { "请在 Android 主线程创建浏览页" }
    return BrowserPage(
        view = WebView(context),
        navigate = { view, url -> view.loadUrl(url) },
        refresh = { it.reload() },
        release = { view ->
            bestEffort("移除浏览页") { (view.parent as? ViewGroup)?.removeView(view) }
            bestEffort("停止网页加载") { view.stopLoading() }
            bestEffort("移除导航回调") { view.webViewClient = WebViewClient() }
            bestEffort("销毁浏览页") { view.destroy() }
        },
    )
}
