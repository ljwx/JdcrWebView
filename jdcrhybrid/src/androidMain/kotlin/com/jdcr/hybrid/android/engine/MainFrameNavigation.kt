package com.jdcr.hybrid.android.engine

import com.jdcr.hybrid.engine.NavigationListener

/** 一次显式加载只交付一个终态。保留后续开始事件，让文档层能识别同地址重载。 */
internal class MainFrameNavigation {
    private var listener: NavigationListener? = null
    private var startedUrl: String? = null
    private var finished = false

    fun begin(listener: NavigationListener) {
        clear()
        this.listener = listener
    }

    fun clear() {
        listener = null
        startedUrl = null
        finished = false
    }

    fun start(url: String) {
        val target = listener ?: return
        startedUrl = url
        target.onPageStarted(url)
    }

    fun finish(url: String) {
        val target = listener ?: return
        if (finished || startedUrl != url) return
        finished = true
        target.onPageFinished(url)
    }

    fun fail(url: String, error: Throwable) {
        val target = listener ?: return
        if (finished || (startedUrl != null && startedUrl != url)) return
        clear()
        target.onPageFailed(url, error)
    }
}
