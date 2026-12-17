package com.jdcr.hybrid.ios

import com.jdcr.hybrid.bridge.BridgeChannel
import kotlinx.serialization.json.JsonPrimitive
import platform.WebKit.*
import platform.darwin.NSObject

private const val HANDLER = "JdcrNative"
private const val INSTALL_PORT = """
    window.JdcrNative = {
        onmessage: null,
        postMessage: raw => window.webkit.messageHandlers.JdcrNative.postMessage(raw)
    };
"""

/** 只安装平台端口，业务协议和会话号由 MessageTransport 与 jdcr-hybrid.js 管理。 */
internal class IosChannel(private val engine: IosWebEngine) : BridgeChannel {
    private var receiver: ((String) -> Unit)? = null
    private var controller: WKUserContentController? = null

    override fun bind(receive: (String) -> Unit) {
        checkMain()
        check(engine.channel == null)
        engine.channel = this
        receiver = receive
    }

    fun install(target: WKUserContentController) {
        controller = target
        target.addScriptMessageHandler(createHandler(), HANDLER)
        target.addUserScript(WKUserScript(INSTALL_PORT, WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart, true))
    }

    private fun createHandler(): WKScriptMessageHandlerProtocol = object : NSObject(), WKScriptMessageHandlerProtocol {
        override fun userContentController(
            userContentController: WKUserContentController,
            didReceiveScriptMessage: WKScriptMessage
        ) {
            val message = didReceiveScriptMessage
            if (userContentController !== controller || message.name != HANDLER) return
            val view = engine.committedView() ?: return
            if (message.webView !== view || !engine.page.accepts(message.frameInfo)) return
            receiver?.invoke(message.body as? String ?: return)
        }
    }

    override fun send(raw: String): Boolean {
        checkMain()
        if (engine.channel !== this) return false
        val view = engine.committedView() ?: return false
        val data = JsonPrimitive(raw).toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        view.evaluateJavaScript("window.JdcrNative.onmessage({data:$data})", null)
        return true
    }

    override fun close() {
        checkMain()
        receiver = null
        if (engine.channel === this) engine.channel = null
        controller?.removeScriptMessageHandlerForName(HANDLER)
        controller?.removeAllUserScripts()
        controller = null
    }
}
