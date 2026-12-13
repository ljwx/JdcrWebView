package com.jdcr.hybrid.bridge

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

sealed class JsReply {
    data class Success(val value: JsonElement = JsonNull) : JsReply()
    data class Failure(val code: String, val message: String? = null) : JsReply()
}
