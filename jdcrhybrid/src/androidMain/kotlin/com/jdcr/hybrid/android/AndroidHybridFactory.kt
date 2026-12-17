package com.jdcr.hybrid.android

import android.content.Context
import android.os.Looper
import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.core.HybridBackend
import com.jdcr.hybrid.core.HybridFactory
import com.jdcr.hybrid.core.hybridResult
import com.jdcr.hybrid.router.JsRouter

class AndroidHybridFactory(
    context: Context,
    private val createBackend: (Context) -> HybridBackend = { localAssetBackend(it) },
    private val createRouter: () -> JsRouter = { JsRouter() }
) : HybridFactory {
    private val application = context.applicationContext

    override fun create(): Result<JdcrHybrid> = hybridResult {
        check(Looper.myLooper() == Looper.getMainLooper()) { "请在主线程创建 Hybrid" }
        val backend = createBackend(application)
        try {
            JdcrHybrid(backend, createRouter())
        } catch (error: Throwable) {
            hybridResult { backend.engine.destroy() }.onFailure(error::addSuppressed)
            throw error
        }
    }
}
