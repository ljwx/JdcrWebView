package com.jdcr.hybrid.preload

import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.core.HybridFactory
import com.jdcr.hybrid.document.Document
import com.jdcr.hybrid.document.PageRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 只拥有尚未被领取的实例。与 Hybrid 共用同一 UI 线程，按最早加入的顺序淘汰。 */
class PreloadManager(
    private val factory: HybridFactory,
    private val capacity: Int = 2,
    private val ttlMs: Long = 60_000,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private class Entry(val hybrid: JdcrHybrid, val document: Document, val job: Job)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val entries = linkedMapOf<String, Entry>()
    private var closed = false
    var enabled = true
        set(value) {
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
        if (entries.size >= capacity) invalidate(entries.keys.first())
        val (hybrid, document) = create(request)
        val entry = Entry(hybrid, document, SupervisorJob(scope.coroutineContext[Job]))
        entries[key] = entry
        scope.launch(entry.job) {
            delay(ttlMs)
            if (entries[key] === entry) invalidate(key)
        }
        scope.launch(entry.job) {
            document.awaitEnd()
            if (entries[key] === entry) invalidate(key)
        }
        return document
    }

    /** 直接转移所有权，包括仍在启动的实例。未命中时现场创建并加载。 */
    fun acquire(key: String, request: PageRequest): JdcrHybrid {
        checkKey(key)
        val entry = usable(key, request) ?: return create(request).first
        entries.remove(key)
        entry.job.cancel()
        return entry.hybrid
    }

    private fun usable(key: String, request: PageRequest): Entry? {
        val entry = entries[key] ?: return null
        if (entry.hybrid.document === entry.document && entry.document.request == request) return entry
        invalidate(key)
        return null
    }

    private fun create(request: PageRequest): Pair<JdcrHybrid, Document> {
        val hybrid = factory.create()
        try {
            return hybrid to hybrid.load(request)
        } catch (error: Throwable) {
            hybrid.destroy()
            throw error
        }
    }

    fun invalidate(key: String) {
        val entry = entries.remove(key) ?: return
        entry.job.cancel()
        entry.hybrid.destroy()
    }

    fun clear() {
        entries.keys.toList().forEach(::invalidate)
    }

    fun close() {
        if (closed) return
        closed = true
        clear()
        scope.cancel()
    }

    private fun checkKey(key: String) {
        check(!closed) { "预加载管理器已关闭" }
        require(key.isNotBlank()) { "预加载 key 不能为空" }
    }
}
