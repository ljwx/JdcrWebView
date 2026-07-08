package com.jdcr.jdcrwebview.bridge

import org.json.JSONArray
import org.json.JSONObject

/**
 * 协议编解码。默认 [JsonBridgeCodec] 使用 JSON,若需二进制 / protobuf 可替换实现。
 */
interface BridgeCodec {
    /** 把 H5 发来的原始字符串解析为请求。 */
    fun decodeRequest(raw: String): BridgeRequest

    /** 把回执编码为发送给 H5 的字符串。 */
    fun encodeResponse(response: BridgeResponse): String

    /** 把事件编码为发送给 H5 的字符串。 */
    fun encodeEvent(event: String, payload: Any?): String
}

/**
 * 基于 org.json 的默认实现。协议格式:
 *  - 请求:  { "id", "type":"request", "method", "params" }
 *  - 回执:  { "id", "type":"response", "status", "body", "message" }
 *  - 事件:  { "type":"event", "event", "payload" }
 */
class JsonBridgeCodec : BridgeCodec {

    override fun decodeRequest(raw: String): BridgeRequest {
        val json = JSONObject(raw)
        return BridgeRequest(
            id = json.optString("id"),
            method = json.optString("method"),
            params = json.optJSONObject("params"),
        )
    }

    override fun encodeResponse(response: BridgeResponse): String {
        return JSONObject().apply {
            put("id", response.id)
            put("type", "response")
            put("status", response.status)
            put("body", wrap(response.body))
            response.message?.let { put("message", it) }
        }.toString()
    }

    override fun encodeEvent(event: String, payload: Any?): String {
        return JSONObject().apply {
            put("type", "event")
            put("event", event)
            put("payload", wrap(payload))
        }.toString()
    }

    /** 把任意 Kotlin 值转成 org.json 可序列化的形式。 */
    private fun wrap(value: Any?): Any {
        return when (value) {
            null -> JSONObject.NULL
            is JSONObject, is JSONArray -> value
            is Map<*, *> -> JSONObject(value.entries.associate { it.key.toString() to wrap(it.value) })
            is Collection<*> -> JSONArray(value.map { wrap(it) })
            is Array<*> -> JSONArray(value.map { wrap(it) })
            is String, is Boolean, is Int, is Long, is Double, is Float -> value
            else -> value.toString()
        }
    }
}
