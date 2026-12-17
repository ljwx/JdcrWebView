package com.jdcr.hybrid.core

import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.engine.WebEngine

/**
 * 每轮文档都创建独立的 Transport。构造期间旧文档可能仍在使用引擎，
 * 注册入口、安装监听等操作留到 JsTransport.bind。
 */
class HybridBackend(
    val engine: WebEngine,
    val createTransport: ((PageRequest) -> JsTransport)? = null,
    val allowRequest: (PageRequest) -> Boolean = { true }
)
