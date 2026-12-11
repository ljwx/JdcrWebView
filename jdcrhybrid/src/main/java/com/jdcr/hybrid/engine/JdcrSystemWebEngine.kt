package com.jdcr.hybrid.engine

import android.content.Context
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView

class JdcrSystemWebEngine(
    context: Context,
    settingsConfigure: WebSettings.() -> Unit = {},
    configure: WebView.() -> Unit = {}
) : JdcrWebEngine {

    private val webView = WebView(context).apply {
        settings.apply { settingsConfigure() }
        configure()
    }

    override val view: View
        get() = webView

    override fun addJavascriptInterface(obj: Any, namespace: String) {
        webView.addJavascriptInterface(obj, namespace)
    }

    override fun removeJavascriptInterface(namespace: String) {
        webView.removeJavascriptInterface(namespace)
    }

    override fun loadUrl(url: String) {
        webView.loadUrl(url)
    }

    override fun destroy() {
        webView.destroy()
    }

}