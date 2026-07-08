package com.jdcr.jdcrwebview.bridge.transport

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.jdcr.jdcrwebview.bridge.BridgeEngine
import com.jdcr.jdcrwebview.bridge.BridgeScripts
import com.jdcr.jdcrwebview.bridge.BridgeTransport
import java.lang.ref.WeakReference

/**
 * 基于 AndroidX WebViewCompat.addWebMessageListener 的传输实现,更安全:
 *  - 支持 allowedOriginRules 精确控制哪些来源可访问 bridge;
 *  - 走 MessagePort,而非把 Java 对象直接注入 window。
 *
 * 需要设备 WebView 支持 WEB_MESSAGE_LISTENER 特性,可用 [isSupported] 判断,
 * 不支持时应回退到 [JsInterfaceTransport]。
 *
 * @param allowedOriginRules 允许访问的来源规则,例如 setOf("https://your.h5.com")。
 *                           默认 "*" 表示所有来源(等价于 JsInterface 的暴露范围)。
 */
class WebMessageTransport(
    private val allowedOriginRules: Set<String> = setOf("*"),
) : BridgeTransport {

    private var webViewRef: WeakReference<WebView> = WeakReference(null)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var replyProxy: JavaScriptReplyProxy? = null
    private var documentStartToken: AutoCloseable? = null

    override fun attach(webView: WebView, engine: BridgeEngine) {
        check(isSupported()) { "WEB_MESSAGE_LISTENER not supported on this device" }
        webViewRef = WeakReference(webView)

        WebViewCompat.addWebMessageListener(
            webView,
            BridgeScripts.NATIVE_OBJECT,
            allowedOriginRules,
        ) { _: WebView, message, _: Uri, _: Boolean, proxy: JavaScriptReplyProxy ->
            replyProxy = proxy
            message.data?.let { engine.receiveFromJs(it) }
        }

        // core 由 document-start 注入;binding(建立收发管线)紧随其后。
        documentStartToken = ScriptInjector.addDocumentStart(
            webView,
            BridgeScripts.CORE + "\n" + BridgeScripts.WEB_MESSAGE_BINDING,
        )
    }

    override fun onPageStarted(webView: WebView) {
        if (documentStartToken != null) return
        ScriptInjector.evaluate(webView, BridgeScripts.CORE + "\n" + BridgeScripts.WEB_MESSAGE_BINDING)
    }

    override fun sendToJs(message: String) {
        val proxy = replyProxy ?: return
        mainHandler.post {
            runCatching { proxy.postMessage(message) }
        }
    }

    override fun release() {
        val webView = webViewRef.get()
        if (webView != null && isSupported()) {
            runCatching {
                WebViewCompat.removeWebMessageListener(webView, BridgeScripts.NATIVE_OBJECT)
            }
        }
        runCatching { documentStartToken?.close() }
        documentStartToken = null
        mainHandler.removeCallbacksAndMessages(null)
        replyProxy = null
        webViewRef.clear()
    }

    companion object {
        fun isSupported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    }
}
