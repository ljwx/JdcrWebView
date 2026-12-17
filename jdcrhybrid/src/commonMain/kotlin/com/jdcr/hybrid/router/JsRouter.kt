package com.jdcr.hybrid.router

import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.core.bestEffort
import com.jdcr.hybrid.exception.JsErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

class JsRouter(
    vararg modules: JsModule,
    private val timeoutMs: Long? = 15000,
    private val jsToNativeError: (Throwable) -> Unit = {}
) {
    init {
        require(timeoutMs == null || timeoutMs > 0) { "JS超时时间必须大于0" }
    }

    private val handlers = buildMap {
        for (module in modules) {
            for ((name, handler) in module.methods) {
                val method = "${module.namespace}.$name"
                require(put(method, handler) == null) {
                    "发现相同JS方法: $method"
                }
            }
        }
    }

    internal fun contains(method: String) = method in handlers

    suspend fun dispatch(method: String, payload: JsonElement = JsonNull): JsReply {
        val handler = handlers[method] ?: return JsReply.Failure(
            JsErrorCode.METHOD_NOT_FOUND,
            message = "没有匹配到当前JS方法:$method"
        )
        return try {
            if (timeoutMs != null) {
                withTimeoutOrNull(timeoutMs) {
                    handler(payload)
                } ?: JsReply.Failure(JsErrorCode.METHOD_REPLY_TIMEOUT, "JS方法回复超时")
            } else {
                handler(payload)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 诊断回调失败也要给网页返回本次业务错误。
            bestEffort("上报 JS 调用错误") { jsToNativeError(e) }
            JsReply.Failure(JsErrorCode.INNER_EXCEPTION, "JS调用原生内部异常")
        }
    }
}
