package com.jdcr.hybrid.engine

import android.view.View

interface JdcrWebEngine {

    val view: View

    fun addJavascriptInterface(obj: Any, namespace: String)

    fun removeJavascriptInterface(namespace: String)

    fun loadUrl(url: String)

    fun destroy()

}