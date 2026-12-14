package com.jdcr.hybrid

import android.webkit.WebView
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jdcr.hybrid.android.AndroidHybridFactory
import com.jdcr.hybrid.android.bridge.BridgeMode
import com.jdcr.hybrid.android.bridge.WebMessageTransport
import com.jdcr.hybrid.android.engine.SystemWebEngine
import com.jdcr.hybrid.android.host.AndroidHost
import com.jdcr.hybrid.android.localAssetBackend
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.document.UnexpectedNavigationException
import com.jdcr.hybrid.preload.PreloadManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebViewLifecycleTest {
    @Test
    fun movePreservesDraftAndLateReleaseDoesNotDetachNewHost() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withContext(Dispatchers.Main.immediate) {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            val first = FrameLayout(context)
            val second = FrameLayout(context)
            val hybrid = AndroidHybridFactory(context).create()
            try {
                withTimeout(15_000) {
                    val lease = hybrid.attach(AndroidHost(first, owner))
                    val page = hybrid.load(PageRequest("file:///android_asset/editor.html", bridgeEnable = true))
                    page.awaitReady()
                    val view = first.getChildAt(0) as WebView
                    view.evaluate("document.getElementById('title').value = '草稿'")
                    hybrid.transfer(AndroidHost(second, owner))
                    lease.release()
                    assertEquals(0, first.childCount)
                    assertSame(view, second.getChildAt(0))
                    assertSame(page, hybrid.document)
                    assertEquals(JsReply.Success(JsonPrimitive("草稿")), hybrid.callJs("editor.title"))
                    owner.lifecycle.currentState = Lifecycle.State.DESTROYED
                    assertEquals(0, second.childCount)
                }
            } finally {
                hybrid.destroy()
            }
        }
    }

    private suspend fun WebView.evaluate(script: String): String {
        val result = CompletableDeferred<String>()
        evaluateJavascript(script) { result.complete(it) }
        return result.await()
    }

    @Test
    fun sameUrlReloadAfterAcquireEndsDocumentAndAllowsExplicitRetry() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withContext(Dispatchers.Main.immediate) {
            lateinit var view: WebView
            val suffix = "HybridTest/1 Editor/2"
            val factory = AndroidHybridFactory(context, createBackend = {
                val backend = localAssetBackend(it, userAgentSuffix = suffix)
                view = (backend.engine as SystemWebEngine).view
                backend
            })
            val request = PageRequest("file:///android_asset/plain.html")
            val pool = PreloadManager(factory)
            try {
                withTimeout(15_000) {
                    val page = checkNotNull(pool.preload("plain", request))
                    page.awaitReady()
                    val ua = view.settings.userAgentString
                    assertTrue(ua.endsWith(" $suffix"))
                    val hybrid = pool.acquire("plain", request)
                    try {
                        assertSame(page, hybrid.document)
                        assertEquals(ua, view.settings.userAgentString)
                        view.reload()
                        assertTrue(page.awaitEnd() is UnexpectedNavigationException)
                        assertNull(hybrid.document)
                        hybrid.load(request).awaitReady()
                        assertEquals(ua, view.settings.userAgentString)
                    } finally {
                        hybrid.destroy()
                    }
                }
            } finally {
                pool.close()
            }
        }
    }

    @Test
    fun reloadWithJsInterface() = verifyReload(BridgeMode.JS_INTERFACE)

    @Test
    fun reloadWithWebMessage() {
        assumeTrue(WebMessageTransport.isSupported())
        verifyReload(BridgeMode.WEB_MESSAGE)
    }

    private fun verifyReload(mode: BridgeMode) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withContext(Dispatchers.Main.immediate) {
            lateinit var view: WebView
            val factory = AndroidHybridFactory(context, createBackend = {
                val backend = localAssetBackend(it, mode)
                view = (backend.engine as SystemWebEngine).view
                backend
            })
            val editor = PageRequest("file:///android_asset/editor.html", bridgeEnable = true)
            val plain = PageRequest("file:///android_asset/plain.html")
            val pool = PreloadManager(factory)
            val prepared = pool.preload("editor", editor)
            val hybrid = try {
                pool.acquire("editor", editor)
            } finally {
                pool.close()
            }
            try {
                assertSame(prepared, hybrid.document)
                withTimeout(30_000) {
                    assertEquals(JsReply.Success(JsonPrimitive("")), hybrid.callJs("editor.title"))
                    repeat(3) {
                        hybrid.load(editor)
                        hybrid.load(editor).awaitReady()
                        assertEquals(JsReply.Success(JsonPrimitive("")), hybrid.callJs("editor.title"))
                        hybrid.load(plain)
                        hybrid.load(plain).awaitReady()
                        val noBridge = "document.title === '普通页' && !window.JdcrNative && !window.JdcrInterface"
                        assertEquals("true", view.evaluate(noBridge))
                    }
                    hybrid.load(editor).awaitReady()
                    assertEquals(JsReply.Success(JsonPrimitive("")), hybrid.callJs("editor.title"))
                }
            } finally {
                hybrid.destroy()
            }
        }
    }
}
