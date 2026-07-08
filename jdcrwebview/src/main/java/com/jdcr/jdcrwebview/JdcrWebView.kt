package com.jdcr.jdcrwebview

import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.jdcr.jdcrwebview.bridge.BridgeEngine
import com.jdcr.jdcrwebview.bridge.BridgePlugin
import com.jdcr.jdcrwebview.bridge.BridgeTransport
import com.jdcr.jdcrwebview.bridge.transport.JsInterfaceTransport
import com.jdcr.jdcrwebview.bridge.transport.WebMessageTransport

/**
 * 对外的 WebView 容器,内置 Bridge。
 *
 * 用法:
 * ```
 * jdcrWebView.register(DevicePlugin(host))
 *            .register(AudioPlugin())
 * jdcrWebView.load("https://your.h5.com")
 * jdcrWebView.postEvent("work.loaded", payload)
 * ```
 *
 * 底层 transport 默认自动选择(设备支持则用更安全的 WebMessage,否则 JsInterface),
 * 也可通过 [setup] 显式指定。H5 侧只依赖 window.NativeBridge,不感知任何具体实现。
 */
class JdcrWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr), IJdcrWebView {

    private val bridgeWebView = BridgeWebView(context)

    override val engine: BridgeEngine = BridgeEngine()

    private var transport: BridgeTransport = defaultTransport()
    private var attached = false
    private var externalClient: WebViewClient? = null

    /** 暴露底层 WebView 以便设置 settings / WebChromeClient 等高级用法。 */
    val webView: WebView get() = bridgeWebView

    private val internalClient = object : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            transport.onPageStarted(view)
            externalClient?.onPageStarted(view, url, favicon)
                ?: super.onPageStarted(view, url, favicon)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            externalClient?.onPageFinished(view, url) ?: super.onPageFinished(view, url)
        }
    }

    init {
        addView(
            bridgeWebView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        bridgeWebView.webViewClient = internalClient
    }

    /**
     * 显式配置 transport(必须在首次 [load] 前调用)。不调用则使用默认自动选择。
     */
    fun setup(transport: BridgeTransport): JdcrWebView {
        check(!attached) { "setup() must be called before load()" }
        this.transport = transport
        return this
    }

    /** 设置业务自己的 WebViewClient,bridge 相关回调会被内部先行处理再转发。 */
    fun setWebViewClient(client: WebViewClient) {
        externalClient = client
    }

    private fun ensureAttached() {
        if (attached) return
        engine.attach(transport)
        transport.attach(bridgeWebView, engine)
        attached = true
    }

    override fun register(plugin: BridgePlugin): JdcrWebView {
        engine.register(plugin)
        return this
    }

    override fun unregister(namespace: String) = engine.unregister(namespace)

    override fun postEvent(event: String, payload: Any?) = engine.postEvent(event, payload)

    override fun load(url: String) {
        ensureAttached()
        bridgeWebView.loadUrl(url)
    }

    override fun destroy() {
        transport.release()
        engine.release()
        removeView(bridgeWebView)
        bridgeWebView.destroy()
    }

    private fun defaultTransport(): BridgeTransport =
        if (WebMessageTransport.isSupported()) WebMessageTransport() else JsInterfaceTransport()
}
