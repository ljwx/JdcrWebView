package com.jdcr.hybrid

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jdcr.hybrid.android.host.AndroidHost
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.router.JsModule
import com.jdcr.hybrid.router.JsRouter
import kotlinx.serialization.json.JsonPrimitive

internal fun ComponentActivity.showLayout(layout: Int) {
    setContentView(layout)
    val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars =
            insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        WindowInsetsCompat.CONSUMED
    }
    ViewCompat.requestApplyInsets(root)
}

internal fun ComponentActivity.onClick(id: Int, action: () -> Unit) {
    findViewById<View>(id).setOnClickListener { action() }
}

internal fun ComponentActivity.host(id: Int, label: String): AndroidHost {
    val module = JsModule("screen", mapOf("name" to { JsReply.Success(JsonPrimitive(label)) }))
    return AndroidHost(findViewById(id), this, JsRouter(module))
}
