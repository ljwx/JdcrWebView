package com.jdcr.jdcrwebview.bridge

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 调度核心:不感知具体 transport,不感知具体业务。
 *
 *  H5 → [receiveFromJs] → 找到匹配的 [BridgePlugin] → 插件回执 → [BridgeTransport.sendToJs]
 *  Native → [postEvent] → [BridgeTransport.sendToJs]
 *
 * 线程安全:插件列表用 [CopyOnWriteArrayList];回执去重用 [pending] 集合。
 */
class BridgeEngine(
    private val codec: BridgeCodec = JsonBridgeCodec(),
) {

    private val plugins = CopyOnWriteArrayList<BridgePlugin>()

    /** 尚未回执的请求 id。用于去重(插件多次回执只认第一次)与异常兜底。 */
    private val pending = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var transport: BridgeTransport? = null

    fun attach(transport: BridgeTransport) {
        this.transport = transport
    }

    fun register(plugin: BridgePlugin): BridgeEngine {
        plugins.removeAll { it.namespace == plugin.namespace }
        plugins.add(plugin)
        return this
    }

    fun unregister(namespace: String) {
        plugins.removeAll { it.namespace == namespace }
    }

    /** H5 侧调用入口。raw 为编码后的请求字符串。可能运行在任意线程。 */
    fun receiveFromJs(raw: String) {
        val request = try {
            codec.decodeRequest(raw)
        } catch (e: Throwable) {
            Log.w(TAG, "decode request failed: $raw", e)
            return
        }

        if (request.id.isEmpty() || request.method.isEmpty()) {
            Log.w(TAG, "invalid request: $raw")
            return
        }

        val plugin = plugins.firstOrNull { it.canHandle(request.method) }
        if (plugin == null) {
            reply(BridgeResponse.error(request.id, BridgeStatus.NOT_FOUND, "method not found: ${request.method}"))
            return
        }

        pending.add(request.id)
        try {
            plugin.handle(request) { response -> reply(response) }
        } catch (e: Throwable) {
            Log.e(TAG, "plugin ${plugin.namespace} handle error", e)
            reply(BridgeResponse.error(request.id, BridgeStatus.ERROR, e.message ?: e.toString()))
        }
    }

    /** Native 主动向 H5 广播事件(单向,无回执)。 */
    fun postEvent(event: String, payload: Any? = null) {
        transport?.sendToJs(codec.encodeEvent(event, payload))
            ?: Log.w(TAG, "postEvent before transport attached: $event")
    }

    private fun reply(response: BridgeResponse) {
        // 去重:同一 id 只回执一次。
        if (!pending.remove(response.id)) {
            Log.w(TAG, "duplicated or unknown response ignored: ${response.id}")
            return
        }
        val transport = this.transport
        if (transport == null) {
            Log.w(TAG, "reply before transport attached: ${response.id}")
            return
        }
        transport.sendToJs(codec.encodeResponse(response))
    }

    fun release() {
        plugins.forEach { runCatching { it.onRelease() } }
        plugins.clear()
        pending.clear()
        transport = null
    }

    private companion object {
        const val TAG = "BridgeEngine"
    }
}
