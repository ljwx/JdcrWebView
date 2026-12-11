package com.jdcr.hybrid.transport

import kotlinx.serialization.json.JsonElement

sealed interface JdcrJsReply {
    data class Success(val value: JsonElement) : JdcrJsReply
    data class Failure(val code: String) : JdcrJsReply
}

class JdcrJsCall(
    val method: String,
    val payload: JsonElement,
    val reply: ((JdcrJsReply) -> Unit)? = null
)

interface JdcrJsTransport {

    fun bind(onCall: (JdcrJsCall) -> Unit)

    fun close()

}