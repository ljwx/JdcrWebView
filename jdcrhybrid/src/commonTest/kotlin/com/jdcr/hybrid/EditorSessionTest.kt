package com.jdcr.hybrid

import com.jdcr.hybrid.bridge.JsCall
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.bridge.dsbridge.DsBridgePort
import com.jdcr.hybrid.bridge.dsbridge.DsBridgeTransport
import com.jdcr.hybrid.core.HybridBackend
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.engine.NavigationListener
import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.exception.JsErrorCode
import com.jdcr.hybrid.preload.PreloadManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 以 ToolsSDK 的 loadWorkById 和 saveWork 参数验证端口契约，回包使用适配后的 JsReply。 */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorSessionTest {
    private class Call(val method: String, val payload: JsonElement, val reply: (JsReply) -> Unit) {
        var releases = 0
    }

    private class Port : DsBridgePort {
        val calls = mutableListOf<Call>()
        var unbinds = 0
        override fun bind(onReady: (Result<Unit>) -> Unit, onCall: (JsCall) -> Unit): () -> Unit {
            onReady(Result.success(Unit))
            return { unbinds++ }
        }

        override fun callHandler(method: String, payload: JsonElement, reply: (JsReply) -> Unit): () -> Unit {
            val call = Call(method, payload, reply)
            calls.add(call)
            return { call.releases++ }
        }

        override fun emitEvent(name: String, payload: JsonElement) = false
    }

    private class Engine : WebEngine {
        var loads = 0
        var destroys = 0
        override fun loadUrl(url: String, listener: NavigationListener) { loads++ }
        override fun stopLoading() = Unit
        override fun setActive(active: Boolean) = Unit
        override fun setOnInvalidatedListener(listener: (() -> Unit)?) = Unit
        override fun destroy() { destroys++ }
    }

    private val port = Port()
    private val engine = Engine()

    private suspend fun TestScope.withEditor(block: suspend (JdcrHybrid) -> Unit) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pool = PreloadManager(factory = {
            val backend = HybridBackend(engine, createTransport = { DsBridgeTransport(port, timeoutMs = 200) })
            Result.success(JdcrHybrid(backend, dispatcher = dispatcher))
        }, dispatcher = dispatcher)
        val page = PageRequest("https://editor.test/", bridgeEnable = true)
        val document = checkNotNull(pool.preload("editor", page))
        assertTrue(document.awaitReady())
        val editor = pool.acquire("editor", page).getOrThrow()
        pool.close()
        try {
            assertSame(document, editor.document)
            assertFalse(editor.isAttached)
            block(editor)
        } finally {
            editor.destroy()
        }
        assertEquals(1, engine.loads)
        assertEquals(1, engine.destroys)
        assertEquals(1, port.unbinds)
        assertTrue(port.calls.all { it.releases == 1 })
    }

    private fun load(workId: String) = buildJsonObject {
        put("type", "workId")
        put("workId", workId)
    }

    @Test
    fun replacingLoadIgnoresLateCallbackButKeepsOriginalSave() = runTest {
        withEditor { editor ->
            val document = editor.document
            val saveArgs = buildJsonObject {
                put("work_id", "A")
                put("work_name", "作品 A")
                put("traceId", "save-a")
            }
            val first = async { editor.callJsLatest("editor", "application.loadWork", load("A")) }
            val save = async { editor.callJs("application.saveWork", saveArgs) }
            runCurrent()
            val next = async { editor.callJsLatest("editor", "application.loadWork", load("B")) }
            runCurrent()

            val (a, saving, b) = port.calls
            assertEquals(listOf("application.loadWork", "application.saveWork", "application.loadWork"),
                port.calls.map { it.method })
            assertEquals(listOf(load("A"), saveArgs, load("B")), port.calls.map { it.payload })
            assertTrue(first.isCancelled)
            assertEquals(listOf(1, 0, 0), port.calls.map { it.releases })
            a.reply(JsReply.Success(JsonPrimitive("late A")))
            runCurrent()
            assertTrue(next.isActive && save.isActive)
            b.reply(JsReply.Success(JsonPrimitive("B")))
            assertEquals(JsReply.Success(JsonPrimitive("B")), next.await())
            saving.reply(JsReply.Success(JsonPrimitive("saved A")))
            assertEquals(JsReply.Success(JsonPrimitive("saved A")), save.await())
            assertSame(document, editor.document)
        }
    }

    @Test
    fun timeoutAllowsSameKeyRetryAndExitUnregistersRemainingWork() = runTest {
        withEditor { editor ->
            val timeout = editor.callJsLatest("editor", "application.loadWork", load("A"))
            assertEquals(JsReply.Failure(JsErrorCode.METHOD_REPLY_TIMEOUT), timeout)
            assertEquals(200L, testScheduler.currentTime)
            assertEquals(1, port.calls.single().releases)
            val retry = async { editor.callJsLatest("editor", "application.loadWork", load("A")) }
            runCurrent()
            port.calls.first().reply(JsReply.Success())
            runCurrent()
            assertTrue(retry.isActive)
            editor.destroy()
            retry.join()
            assertTrue(retry.isCancelled)
            port.calls[1].reply(JsReply.Success())
            assertEquals(JsReply.Failure(JsErrorCode.NO_DOCUMENT), editor.callJs("application.loadWork"))
            assertEquals(2, port.calls.size)
        }
    }
}
