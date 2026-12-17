package com.jdcr.hybrid.bridge

import com.jdcr.hybrid.exception.JsErrorCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 协议约束与页面、平台实现无关。大小按 UTF-16 代码单元计。 */
internal object BridgeProtocol {
    const val VERSION = 1
    const val MAX_CHARS = 256 * 1024
    const val MAX_CALLS = 32
    private const val MAX_DEPTH = 64

    fun validName(value: String) = value.isNotBlank() && value.length <= 128

    fun decode(raw: String): JsonObject? {
        if (raw.length > MAX_CHARS || !withinDepth(raw)) return null
        val message = try {
            Json.parseToJsonElement(raw) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
        return message?.takeIf { it["v"] == JsonPrimitive(VERSION) }
    }

    // 在 JSON 解析前限制嵌套，跳过字符串中的括号和转义引号。
    private fun withinDepth(raw: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in raw) {
            when {
                escaped -> escaped = false
                quoted && char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted
                quoted -> continue
                char == '[' || char == '{' -> if (++depth > MAX_DEPTH) return false
                char == ']' || char == '}' -> if (--depth < 0) return false
            }
        }
        return depth == 0 && !quoted
    }

    fun encode(session: String, type: String, fields: Map<String, JsonElement>): String? {
        val raw = buildJsonObject {
            put("v", VERSION)
            put("session", session)
            put("type", type)
            fields.forEach { (key, value) -> put(key, value) }
        }.toString()
        return raw.takeIf { it.length <= MAX_CHARS && withinDepth(it) }
    }

    fun result(id: String, reply: JsReply) = buildJsonObject {
        put("id", id)
        when (reply) {
            is JsReply.Success -> put("value", reply.value)
            is JsReply.Failure -> {
                put("error", reply.code.takeIf(::validName) ?: "NATIVE_ERROR")
                reply.message?.let { put("message", it.take(1024)) }
            }
        }
    }

    fun reply(frame: JsonObject): JsReply {
        val error = frame.text("error")
        return when {
            error != null -> JsReply.Failure(error, frame.text("message", 1024))
            "error" in frame || "value" !in frame -> JsReply.Failure(JsErrorCode.INVALID_JS_RESULT)
            else -> JsReply.Success(frame["value"] ?: JsonNull)
        }
    }
}

internal fun JsonObject.text(key: String, limit: Int = 128): String? {
    val value = this[key] as? JsonPrimitive ?: return null
    return value.content.takeIf { value.isString && it.isNotBlank() && it.length <= limit }
}
