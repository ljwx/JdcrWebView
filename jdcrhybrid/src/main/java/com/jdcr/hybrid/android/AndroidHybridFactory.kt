package com.jdcr.hybrid.android

import android.content.Context
import android.os.Looper
import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.android.bridge.JsInterfaceTransport
import com.jdcr.hybrid.android.engine.SystemWebEngine
import com.jdcr.hybrid.core.HybridBackend
import com.jdcr.hybrid.core.HybridFactory
import com.jdcr.hybrid.router.JsRouter

class AndroidHybridFactory(
    context: Context,
    private val createBackend: (Context) -> HybridBackend = ::localAssetBackend,
    private val createRouter: () -> JsRouter = { JsRouter() }
) : HybridFactory {
    private val application = context.applicationContext

    override fun create(): JdcrHybrid {
        check(Looper.myLooper() == Looper.getMainLooper()) { "请在主线程创建 Hybrid" }
        val backend = createBackend(application)
        return try {
            JdcrHybrid(backend, createRouter())
        } catch (error: Throwable) {
            backend.engine.destroy()
            throw error
        }
    }
}

/** 默认只运行随包发布的可信页面。联网内容应提供自己的后端与来源策略。 */
private fun localAssetBackend(context: Context): HybridBackend {
    val engine = SystemWebEngine(context, allowNavigation = { false }) {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        blockNetworkLoads = true
    }
    return HybridBackend(
        engine = engine,
        createTransport = { JsInterfaceTransport(engine.view) },
        allowRequest = { it.url.matches(Regex("file:///android_asset/[a-zA-Z0-9_/-]+[.]html")) }
    )
}
