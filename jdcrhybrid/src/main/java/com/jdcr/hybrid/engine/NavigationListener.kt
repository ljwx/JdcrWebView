package com.jdcr.hybrid.engine

interface NavigationListener {
    fun onPageStarted(url: String) {}

    fun onPageFinished(url: String)

    fun onPageFailed(url: String, error: Throwable)
}
