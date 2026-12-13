package com.jdcr.hybrid.jsmodule

import android.os.Handler
import android.os.Looper
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.router.JsModule
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume

/** 离屏也能执行，不持有 Activity。 */
fun editorModule(onReady: (Long) -> Unit) = JsModule(
    "editor", mapOf(
        "ready" to { args ->
            val elapsed = (args as? JsonObject)?.get("elapsedMs").toString().toLongOrNull()
            if (elapsed != null) onReady(elapsed)
            JsReply.Success()
        },
        "getContent" to { args ->
            if ((args as? JsonObject)?.get("workId") != JsonPrimitive("demo-001")) {
                JsReply.Failure("WORK_NOT_FOUND", "作品不存在")
            } else {
                val author = awaitCallback(350) { "林小满" }
                val story =
                    awaitCallback(550) { "傍晚，最后一班渡船靠岸了。船上只有一封写给明天的信。" }
                JsReply.Success(buildJsonObject {
                    put("id", "demo-001")
                    put("title", "渡口来信")
                    put("content", story)
                    put("author", buildJsonObject { put("name", author) })
                    put("tags", buildJsonArray {
                        add(JsonPrimitive("短篇"))
                        add(JsonPrimitive("海边"))
                    })
                })
            }
        }
    )
)

// 模拟可取消的外部回调。换页或超时会撤销尚未执行的任务。
private suspend fun awaitCallback(delayMs: Long, read: () -> String): String =
    suspendCancellableCoroutine { continuation ->
        val handler = Handler(Looper.getMainLooper())
        val callback = Runnable { continuation.resume(read()) }
        handler.postDelayed(callback, delayMs)
        continuation.invokeOnCancellation { handler.removeCallbacks(callback) }
    }
