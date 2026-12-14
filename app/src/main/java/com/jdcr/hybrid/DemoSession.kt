package com.jdcr.hybrid

import android.content.Context
import com.jdcr.hybrid.android.AndroidHybridFactory
import com.jdcr.hybrid.android.localAssetBackend
import com.jdcr.hybrid.android.bridge.BridgeMode
import com.jdcr.hybrid.document.Document
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.jsmodule.editorModule
import com.jdcr.hybrid.preload.PreloadManager
import com.jdcr.hybrid.router.JsRouter
import kotlinx.coroutines.flow.MutableStateFlow

/** 一次编辑流程拥有一个会话。两个 Activity 只传流程 ID。 */
internal class DemoSession private constructor(context: Context) {
    companion object {
        const val ID = "demoSession"
        private const val KEY = "demo-user/demo-001"
        private val sessions = mutableMapOf<String, DemoSession>()

        fun obtain(id: String, context: Context) = sessions.getOrPut(id) {
            DemoSession(context.applicationContext)
        }

        fun finish(id: String) {
            val session = sessions.remove(id) ?: return
            session.reset()
            session.preloads.close()
        }
    }

    val editor = PageRequest(
        "file:///android_asset/editor.html", bridgeEnable = true,
        allowedMethods = setOf("editor.ready", "editor.getContent", "screen.name")
    )
    val plain = PageRequest("file:///android_asset/plain.html")
    val status = MutableStateFlow("按需加载 · 打开时创建引擎")
    var mode = BridgeMode.AUTO
        private set
    private val factory =
        AndroidHybridFactory(context, createBackend = { localAssetBackend(it, mode) }) {
            JsRouter(editorModule { ms -> status.value = "已收到 editor.ready · $ms ms" })
        }
    private val preloads = PreloadManager(factory, capacity = 1)
    val enabled get() = preloads.enabled
    var hybrid: JdcrHybrid? = null
        private set
    var sequence = 0
    var prepared: Document? = null
        private set

    fun select(mode: BridgeMode) {
        if (hybrid != null) return
        preloads.clear()
        prepared = null
        this.mode = mode
    }

    fun prepare(enabled: Boolean) {
        preloads.enabled = enabled
        val next = preloads.preload(KEY, editor)
        if (next != null && prepared === next) return
        prepared = next
        status.value = when {
            !enabled -> "按需加载 · 打开时创建引擎"
            next == null -> "预加载失败 · 打开时重试"
            else -> "离屏加载中 · 随时可以打开"
        }
    }

    fun open(initialPage: PageRequest = editor): JdcrHybrid? {
        hybrid?.takeUnless { it.isDestroyed }?.let { return it }
        val instance = preloads.acquire(KEY, initialPage).getOrNull() ?: return null
        if (prepared == null || prepared !== instance.document) status.value = "现场加载中"
        prepared = null
        hybrid = instance
        return instance
    }

    fun reset() {
        hybrid?.destroy()
        hybrid = null
        preloads.clear()
        prepared = null
        sequence = 0
    }
}
