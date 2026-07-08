package com.jdcr.jdcrwebview

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView

/**
 * 内部 WebView。仅承担渲染与承载 bridge,默认开启常用能力。
 * 对外统一通过 [JdcrWebView] 暴露,业务不直接持有该类。
 */
@SuppressLint("SetJavaScriptEnabled")
internal class BridgeWebView(context: Context) : WebView(context.applicationContext) {
    init {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
        }
    }
}
