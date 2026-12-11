package com.jdcr.hybrid.transport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

typealias JsHandler = suspend (JsonElement) -> JdcrJsReply

class JdcrJsModule(val namespace: String, val method: Map<String, JsHandler>)

class JdcrJsRouter(
    vararg modules: JdcrJsModule,
    private val timeoutMs: Long = 5000,
    private val onError: (Exception) -> Unit = {}
) {

    init {
        require(timeoutMs > 0)
    }

    private val handlers = buildMap {
        for (module in modules) {
            require(module.namespace.isNotEmpty())
            for ((name, handler) in module.method) {
                require(name.isNotBlank() && '.' !in name)
                val method = "${module.namespace}.$name"
                require(put(method, handler) == null) {
                    "重复注册的JS方法:$method"
                }
            }
        }
    }

    suspend fun dispatch(method: String, payload: JsonElement): JdcrJsReply {
        val handler = handlers[method] ?: return JdcrJsReply.Failure("js方法不存在")

        return try {
            withTimeoutOrNull(timeoutMs) { handler(payload) } ?: JdcrJsReply.Failure("js调用超时")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
            JdcrJsReply.Failure("内部异常")
        }
    }

}