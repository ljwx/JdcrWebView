package com.jdcr.hybrid.bridge

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

interface JsTransport {
    fun bind(onCall: (JsCall) -> Unit)

    suspend fun awaitBridgeReady()

    suspend fun callJs(method: String, payload: JsonElement = JsonNull): JsReply

    fun emitEvent(name: String, payload: JsonElement = JsonNull): Boolean

    /** 仅释放本轮监听、绑定和待回包任务。允许未绑定或重复关闭，不能销毁共享引擎。 */
    fun close()
}
