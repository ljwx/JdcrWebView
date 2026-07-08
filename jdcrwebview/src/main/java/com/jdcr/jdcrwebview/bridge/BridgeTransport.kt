package com.jdcr.jdcrwebview.bridge

import android.webkit.WebView

/**
 * 底层传输通道。负责:
 *  1. 把 H5 发来的消息交给 [BridgeEngine.receiveFromJs];
 *  2. 把 native 的消息([sendToJs])投递到 H5。
 *
 * 常见实现:JsInterfaceTransport / WebMessageTransport / DsBridgeTransport / UrlSchemeTransport。
 * 上层业务与协议层不感知具体实现,可随时替换。
 */
interface BridgeTransport {

    /** 绑定到 WebView 与 Engine。此处完成 JS 注入、注册回调入口等。 */
    fun attach(webView: WebView, engine: BridgeEngine)

    /**
     * WebViewClient.onPageStarted 回调时触发。当 document-start 注入不可用时,
     * 在此兜底注入 glue。默认不做任何事。
     */
    fun onPageStarted(webView: WebView) {}

    /** 把一条已编码好的消息发送给 H5。实现需保证在主线程执行 evaluateJavascript。 */
    fun sendToJs(message: String)

    /** 释放资源(移除注入、解绑端口等)。 */
    fun release()
}
