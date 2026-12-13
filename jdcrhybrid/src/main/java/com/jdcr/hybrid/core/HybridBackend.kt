package com.jdcr.hybrid.core

import com.jdcr.hybrid.bridge.JsTransport
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.engine.WebEngine

/** 工厂为每台引擎配对兼容的通信实现。每轮文档都创建新的 Transport。 */
class HybridBackend(
    val engine: WebEngine,
    val createTransport: ((PageRequest) -> JsTransport)? = null,
    val allowRequest: (PageRequest) -> Boolean = { true }
)
