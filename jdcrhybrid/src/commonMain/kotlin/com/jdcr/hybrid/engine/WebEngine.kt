package com.jdcr.hybrid.engine

interface WebEngine {
    fun loadUrl(url: String, listener: NavigationListener)

    fun stopLoading()

    fun setActive(active: Boolean)

    fun setOnInvalidatedListener(listener: (() -> Unit)? = null)

    fun destroy()
}
