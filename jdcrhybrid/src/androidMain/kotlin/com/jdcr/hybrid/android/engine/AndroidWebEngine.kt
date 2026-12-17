package com.jdcr.hybrid.android.engine

import android.content.Context
import android.view.View
import com.jdcr.hybrid.engine.WebEngine

interface AndroidWebEngine : WebEngine {
    val view: View

    fun bindHostContext(context: Context)

    fun clearHostContext()
}
