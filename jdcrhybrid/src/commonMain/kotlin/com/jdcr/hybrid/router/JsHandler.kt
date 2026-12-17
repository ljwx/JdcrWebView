package com.jdcr.hybrid.router

import com.jdcr.hybrid.bridge.JsReply
import kotlinx.serialization.json.JsonElement

typealias JsHandler = suspend (payload: JsonElement) -> JsReply
