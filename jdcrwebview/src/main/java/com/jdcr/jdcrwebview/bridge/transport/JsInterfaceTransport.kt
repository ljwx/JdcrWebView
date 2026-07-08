package com.jdcr.jdcrwebview.bridge.transport

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.jdcr.jdcrwebview.bridge.BridgeEngine
import com.jdcr.jdcrwebview.bridge.BridgeScripts
import com.jdcr.jdcrwebview.bridge.BridgeTransport
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * 基于 addJavascriptInterface 的传输实现。兼容性最好(minSdk 全支持),作为默认 transport。
 *
 * 安全提示:addJavascriptInterface 会把入口暴露给页面内所有 frame。若需严格的来源控制,
 * 使用 [WebMessageTransport](支持 allowedOriginRules)。
 *
 * 注意:@JavascriptInterface 方法运行在 WebView 的 JavaBridge 线程,不是主线程;
 * 因此发送(evaluateJavascript)时统一切回主线程。
 */
class JsInterfaceTransport : BridgeTransport {

    private var webViewRef: WeakReference<WebView> = WeakReference(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var documentStartToken: AutoCloseable? = null

    @SuppressLint("JavascriptInterface", "AddJavascriptInterface")
    override fun attach(webView: WebView, engine: BridgeEngine) {
        webViewRef = WeakReference(webView)
        webView.addJavascriptInterface(NativeEntry(engine), BridgeScripts.NATIVE_OBJECT)
        // 优先 document-start 注入 core + binding;不支持时交由外部在 onPageStarted 兜底。
        documentStartToken = ScriptInjector.addDocumentStart(
            webView,
            BridgeScripts.CORE + "\n" + BridgeScripts.JS_INTERFACE_BINDING,
        )
    }

    /** onPageStarted 兜底注入(仅当 document-start 特性不可用时需要)。 */
    override fun onPageStarted(webView: WebView) {
        if (documentStartToken != null) return
        ScriptInjector.evaluate(webView, BridgeScripts.CORE + "\n" + BridgeScripts.JS_INTERFACE_BINDING)
    }

    override fun sendToJs(message: String) {
        val webView = webViewRef.get() ?: return
        val script = "window.${BridgeScripts.DISPATCH_FN}(${JSONObject.quote(message)})"
        mainHandler.post {
            webViewRef.get()?.evaluateJavascript(script, null)
        }
    }

    override fun release() {
        runCatching { documentStartToken?.close() }
        documentStartToken = null
        webViewRef.get()?.removeJavascriptInterface(BridgeScripts.NATIVE_OBJECT)
        mainHandler.removeCallbacksAndMessages(null)
        webViewRef.clear()
    }

    /** 暴露给 H5 的唯一入口。 */
    private class NativeEntry(private val engine: BridgeEngine) {
        @JavascriptInterface
        fun postMessage(message: String) {
            engine.receiveFromJs(message)
        }
    }
}
