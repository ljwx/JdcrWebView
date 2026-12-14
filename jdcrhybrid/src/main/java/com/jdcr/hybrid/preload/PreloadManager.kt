package com.jdcr.hybrid.preload

import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.core.HybridFactory
import com.jdcr.hybrid.core.OwnerThread
import com.jdcr.hybrid.document.Document
import com.jdcr.hybrid.document.PageRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 只拥有尚未被领取的实例。与 Hybrid 共用同一 UI 线程，按最早加入的顺序淘汰。 */
class PreloadManager(
    private val factory: HybridFactory,
    private val capacity: Int = 2,
    private val ttlMs: Long = 60_000,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private class Entry(val hybrid: JdcrHybrid, val document: Document, val watcher: Job) {
        fun destroy() {
            watcher.cancel()
            hybrid.destroy()
        }
    }

    private val thread = OwnerThread()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val entries = linkedMapOf<String, Entry>()
    private var closed = false
    var enabled = true
        set(value) {
            thread.checkCurrent()
            check(!closed) { "预加载管理器已关闭" }
            field = value
            if (!value) clear()
        }

    init {
        require(capacity > 0 && ttlMs > 0) { "容量与有效期必须大于 0" }
    }

    /** 重复请求共享同一轮加载。关闭预加载时不创建引擎。 */
    fun preload(key: String, request: PageRequest): Document? {
        checkKey(key)
        if (!enabled) return null
        usable(key, request)?.let { return it.document }
        val (hybrid, document) = create(request)
        if (!enabled) {
            hybrid.destroy()
            return null
        }

        // 新页面成功启动后再淘汰。销毁会同步唤醒 awaitEnd 的调用者，
        // 因此必须先完成缓存更新，回调重入时才能看到正确的所有者和容量。
        val evicted = when {
            key in entries -> entries.remove(key)
            entries.size >= capacity -> entries.remove(entries.keys.first())
            else -> null
        }
        val watcher = scope.launch {
            withTimeoutOrNull(ttlMs) { document.awaitEnd() }
            if (entries[key]?.document === document) invalidate(key)
        }
        entries[key] = Entry(hybrid, document, watcher)
        evicted?.destroy()
        return document
    }

    /** 直接转移所有权，包括仍在启动的实例。未命中时现场创建并加载。 */
    fun acquire(key: String, request: PageRequest): JdcrHybrid {
        checkKey(key)
        usable(key, request)?.let { entry ->
            entries.remove(key)
            entry.watcher.cancel()
            return entry.hybrid
        }
        val (hybrid, document) = create(request)
        try {
            invalidate(key)
            document.checkActive()
            return hybrid
        } catch (error: Throwable) {
            hybrid.destroy()
            throw error
        }
    }

    private fun usable(key: String, request: PageRequest): Entry? = entries[key]?.takeIf {
        it.hybrid.document === it.document && it.document.request == request
    }

    private fun create(request: PageRequest): Pair<JdcrHybrid, Document> {
        val hybrid = factory.create()
        try {
            val document = hybrid.load(request)
            check(!closed) { "预加载管理器已关闭" }
            return hybrid to document
        } catch (error: Throwable) {
            hybrid.destroy()
            throw error
        }
    }

    fun invalidate(key: String) {
        thread.checkCurrent()
        entries.remove(key)?.destroy()
    }

    fun clear() {
        thread.checkCurrent()
        val removed = entries.values.toList()
        entries.clear()
        var failure: Throwable? = null
        for (entry in removed) {
            try {
                entry.destroy()
            } catch (error: Throwable) {
                if (failure == null) failure = error else failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }

    fun close() {
        thread.checkCurrent()
        if (closed) return
        closed = true
        scope.cancel()
        clear()
    }

    private fun checkKey(key: String) {
        thread.checkCurrent()
        check(!closed) { "预加载管理器已关闭" }
        require(key.isNotBlank()) { "预加载 key 不能为空" }
    }
}
