package com.jdcr.hybrid.bridge

/** 一个文档独占的双向文本通道。接收和发送在 UI 线程串行执行。 */
internal interface BridgeChannel {
    fun bind(receive: (String) -> Unit)
    fun send(raw: String): Boolean
    fun close()
}
