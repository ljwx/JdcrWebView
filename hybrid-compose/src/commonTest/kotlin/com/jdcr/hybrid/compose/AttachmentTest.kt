package com.jdcr.hybrid.compose

import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.core.HybridBackend
import com.jdcr.hybrid.engine.NavigationListener
import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.host.HybridHost
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.*

class AttachmentTest {
    @Test fun customFactoryFailureIsObservable() {
        val failure = IllegalStateException("unavailable")
        assertSame(failure, createHybrid { throw failure }.exceptionOrNull())
        assertFailsWith<CancellationException> { createHybrid { throw CancellationException() } }
    }

    @Test fun cancelledAndFailedObserversReleaseBeforeRetry() {
        var releases = 0
        val host = object : HybridHost {
            override fun prepare(engine: WebEngine) = this
            override fun isSameTarget(other: HybridHost) = this === other
            override fun bind(engine: WebEngine, lease: HostLease): () -> Unit = { releases++ }
        }
        val engine = object : WebEngine {
            override fun loadUrl(url: String, listener: NavigationListener) = Unit
            override fun stopLoading() = Unit
            override fun setActive(active: Boolean) = Unit
            override fun setOnInvalidatedListener(listener: (() -> Unit)?) = Unit
            override fun destroy() = Unit
        }
        val hybrid = JdcrHybrid(HybridBackend(engine))
        try {
            val cancel = CancellationException("host removed")
            assertSame(cancel, assertFailsWith<CancellationException> {
                notifyAttachment(hybrid.attach(host), { throw cancel }) { fail("取消不能走错误回调") }
            })
            assertEquals(1, releases)

            var callbacks = 0
            assertNull(notifyAttachment(hybrid.attach(host), { error("attach") }) {
                assertEquals("attach", it.message)
                assertEquals(2, releases)
                callbacks++
                error("diagnostics")
            })
            assertEquals(1, callbacks)
            val lease = notifyAttachment(hybrid.attach(host), {}, { fail(it.message) })
            assertNotNull(lease).release()
            assertEquals(3, releases)
        } finally {
            hybrid.destroy()
        }
    }
}
