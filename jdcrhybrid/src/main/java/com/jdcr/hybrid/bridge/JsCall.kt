package com.jdcr.hybrid.bridge

import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonElement

/** 单向通知没有 reply，请求只返回一次结果。 */
class JsCall(
    val method: String,
    val payload: JsonElement,
    val reply: ((JsReply) -> Unit)? = null
) {
    internal var task: Job? = null
}
