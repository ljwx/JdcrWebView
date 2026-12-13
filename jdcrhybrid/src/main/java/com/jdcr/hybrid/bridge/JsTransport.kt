package com.jdcr.hybrid.bridge

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

interface JsTransport {
    fun bind(onCall: (JsCall) -> Unit)

    suspend fun awaitBridgeReady()

    suspend fun callJs(method: String, payload: JsonElement = JsonNull): JsReply

    fun emitEvent(name: String, payload: JsonElement = JsonNull): Boolean

    fun close()

}
