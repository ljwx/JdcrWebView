package com.jdcr.jdcrwebview.bridge.transport

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * 负责把 glue 脚本注入 H5。优先使用 document-start 注入(页面脚本执行前即可用),
 * 不支持时由 [com.jdcr.jdcrwebview.JdcrWebView] 在 onPageStarted 兜底注入。
 */
internal object ScriptInjector {

    private val allOrigins = setOf("*")

    /**
     * 尝试在文档开始阶段注入脚本。
     * @return 返回可用于移除注入的句柄;若不支持该特性则返回 null(需要兜底注入)。
     */
    fun addDocumentStart(webView: WebView, script: String): AutoCloseable? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return null
        }
        val token = WebViewCompat.addDocumentStartJavaScript(webView, script, allOrigins)
        return AutoCloseable { runCatching { token.remove() } }
    }

    /** 直接 evaluate 注入(兜底用)。需在主线程调用。 */
    fun evaluate(webView: WebView, script: String) {
        webView.evaluateJavascript(script, null)
    }
}
