package com.jdcr.hybrid.example

import android.content.Context
import com.jdcr.hybrid.Hybrid
import com.jdcr.hybrid.HybridPlugin
import com.jdcr.hybrid.adapter.androidEnvironment
import com.jdcr.hybrid.adapter.bridge.WebMessageTransport
import com.jdcr.hybrid.adapter.engine.SystemWebEngine

/**
 * Example of assembling a Hybrid instance in the host app. Factories may capture application
 * services, but the currently mounted Activity belongs to AndroidHost.
 */
class HybridProvider(
    context: Context,
    allowedOrigins: Set<String> = emptySet(),
    private val allowUrl: (String) -> Boolean,
    plugins: List<() -> HybridPlugin> = emptyList(),
    additionalBackends: Map<String, (Hybrid.Environment, Context) -> Hybrid.Backend> = emptyMap()
) {
    private val applicationContext = context.applicationContext
    private val environment = androidEnvironment()
    private val origins = allowedOrigins.toSet()
    private val factories = additionalBackends.toMap()

    init {
        require(SYSTEM_WEB_MESSAGE !in factories && "default" !in factories) {
            "Register custom backends under their own keys"
        }
    }

    private val pluginFactories = plugins.toList()

    /** Create a fresh WebView on the main thread, owned by the caller. */
    fun create(backendKey: String = SYSTEM_WEB_MESSAGE): Hybrid {
        environment.checkUiThread()
        val backend = when (backendKey) {
            "default", SYSTEM_WEB_MESSAGE -> createSystemBackend()
            else -> {
                val factory = factories[backendKey] ?: error("UNKNOWN_BACKEND: $backendKey")
                factory(environment, applicationContext)
            }
        }
        return Hybrid(environment, backend, allowUrl, pluginFactories)
    }

    private fun createSystemBackend(): Hybrid.Backend {
        val engine = SystemWebEngine(environment, applicationContext, allowUrl)
        if (origins.isEmpty()) return Hybrid.Backend(engine)
        return Hybrid.Backend(engine) {
            check(WebMessageTransport.isSupported()) {
                "The installed WebView does not support the reference WebMessage bridge."
            }
            WebMessageTransport(engine.webView, origins, environment)
        }
    }

    companion object {
        const val SYSTEM_WEB_MESSAGE = "android.system.web-message"
    }
}
