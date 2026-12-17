package com.jdcr.hybrid.bridge.dsbridge

import com.jdcr.hybrid.bridge.JsCall
import com.jdcr.hybrid.bridge.JsReply
import kotlinx.serialization.json.JsonElement

/**
 * 由集成方包装既有 DWebView / ICTDSWebView，保留原有方法名、同步对象与序列化协议。
 * 每轮文档独占一个端口。所有方法及回调在 UI 线程，注册失败时由实现回滚。
 */
interface DsBridgePort {
    /** 安装本轮绑定，返回移除本轮命名空间和监听的方法。 */
    fun bind(onReady: (Result<Unit>) -> Unit, onCall: (JsCall) -> Unit): () -> Unit

    /** 包装 callHandler。返回的清理函数在成功、失败、取消或超时时执行一次。 */
    fun callHandler(method: String, payload: JsonElement, reply: (JsReply) -> Unit): () -> Unit

    fun emitEvent(name: String, payload: JsonElement): Boolean
}
