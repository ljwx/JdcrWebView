package com.jdcr.hybrid

import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.core.HybridBackend
import com.jdcr.hybrid.core.OwnerThread
import com.jdcr.hybrid.document.Document
import com.jdcr.hybrid.document.DocumentSession
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.exception.JsErrorCode
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.router.JsRouter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** 一台引擎可以先加载再挂载，也可以挂载后多次换页。所有操作由 UI 线程串行调用。 */
class JdcrHybrid(
    private val backend: HybridBackend,
    private val router: JsRouter = JsRouter(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private val thread = OwnerThread()
    private val engine = backend.engine
    private var currentDocument: DocumentSession? = null
    private var currentLease: HostLease? = null
    private var changingDocument = false
    private var changingHost = false
    var isDestroyed = false
        private set
    val isAttached: Boolean get() = currentLease != null
    val document: Document? get() = currentDocument?.document

    init {
        engine.setOnInvalidatedListener(::destroy)
    }

    /**
     * 显式加载总是新建文档。校验和通信对象构造失败时保留旧文档。
     * 绑定或加载同步失败时抛出原异常，异步结果由返回的 Document 提供。
     */
    fun load(request: PageRequest): Document {
        val snapshot = request.copy(allowedMethods = request.allowedMethods?.toSet())
        return startDocument(snapshot)
    }

    private fun startDocument(request: PageRequest): Document {
        checkAvailable()
        check(!changingDocument) { "正在切换文档" }
        changingDocument = true
        try {
            require(backend.allowRequest(request)) { "当前后端拒绝加载此页面" }
            val transport = if (request.bridgeEnable) {
                val create = checkNotNull(backend.createTransport) { "当前引擎没有配置 JS 通信实现" }
                create(request)
            } else null
            // 构造不注册通信入口，上一轮解绑后才能绑定新桥。
            try {
                clearDocument(IllegalStateException("当前网页已被替换"))
                checkAvailable()
            } catch (error: Throwable) {
                transport?.close()
                throw error
            }
            val session = DocumentSession(
                request, transport, router, dispatcher, { currentLease }, ::onDocumentFailed
            )
            currentDocument = session
            try {
                session.start(engine)
            } catch (error: Throwable) {
                onDocumentFailed(session, error)
                throw error
            }
            // 自定义引擎可以在 loadUrl 返回前同步报告失败。
            session.document.checkActive()
            return session.document
        } finally {
            changingDocument = false
        }
    }

    /** 同一目标重复挂载返回原租约。切换目标需明确调用 transfer。 */
    fun attach(host: HybridHost): HostLease = mount(host, false)

    fun transfer(host: HybridHost): HostLease = mount(host, true)

    private fun mount(host: HybridHost, transfer: Boolean): HostLease {
        checkAvailable()
        check(!changingHost) { "正在切换宿主" }
        changingHost = true
        try {
            host.checkAvailable(engine)
            currentLease?.let {
                if (it.matches(host)) return it
                check(transfer) { "已有宿主，请使用 transfer" }
                releaseLease(it)
            }
            checkAvailable()
            val lease = HostLease(this, host)
            currentLease = lease
            try {
                lease.setBinding(host.bind(engine, lease))
                check(!lease.isReleased) { "挂载过程中宿主已释放" }
                return lease
            } catch (error: Throwable) {
                releaseLease(lease)
                throw error
            }
        } finally {
            changingHost = false
        }
    }

    internal fun releaseLease(lease: HostLease) {
        thread.checkCurrent()
        if (currentLease !== lease) return
        currentLease = null
        val wasChanging = changingHost
        changingHost = true
        try {
            lease.close()
        } finally {
            changingHost = wasChanging
            if (!isDestroyed) engine.setActive(false)
        }
    }

    internal fun setActive(lease: HostLease, active: Boolean) {
        thread.checkCurrent()
        if (currentLease === lease && !isDestroyed) engine.setActive(active)
    }

    /** 只跟随当前文档，可在领取后、挂载前调用。 */
    suspend fun callJs(method: String, payload: JsonElement = JsonNull): JsReply {
        checkAvailable()
        val session = currentDocument ?: return JsReply.Failure(JsErrorCode.NO_DOCUMENT)
        return session.callJs(method, payload)
    }

    /**
     * 同一文档、同一 key 只等待最近的一次调用。被替换的调用抛出 CancellationException。
     * 适合切换内容。取消等待无法撤销已发生的网页操作，不要用于必须完成的保存。
     */
    suspend fun callJsLatest(key: String, method: String, payload: JsonElement = JsonNull): JsReply {
        checkAvailable()
        require(key.isNotBlank()) { "调用 key 不能为空" }
        val session = currentDocument ?: return JsReply.Failure(JsErrorCode.NO_DOCUMENT)
        return session.callJs(method, payload, key)
    }

    internal suspend fun callJs(lease: HostLease, method: String, payload: JsonElement): JsReply {
        checkAvailable()
        check(currentLease === lease) { "宿主已失效" }
        val session = currentDocument ?: return JsReply.Failure(JsErrorCode.NO_DOCUMENT)
        return lease.duringBinding { session.callJs(method, payload) }
    }

    /** 返回 true 表示已提交给桥，网页无需回包。 */
    fun emitEvent(name: String, payload: JsonElement = JsonNull): Boolean {
        checkAvailable()
        return currentDocument?.emitEvent(name, payload) ?: false
    }

    private fun onDocumentFailed(session: DocumentSession, error: Throwable) {
        thread.checkCurrent()
        if (currentDocument !== session) return
        val wasChanging = changingDocument
        changingDocument = true
        try {
            clearDocument(error)
        } finally {
            changingDocument = wasChanging
        }
    }

    private fun clearDocument(cause: Throwable) {
        val previous = currentDocument ?: return
        currentDocument = null
        try {
            engine.stopLoading()
        } finally {
            previous.close(cause)
        }
    }

    fun destroy() {
        thread.checkCurrent()
        if (isDestroyed) return
        isDestroyed = true
        val previous = currentDocument
        currentDocument = null
        try {
            currentLease?.let(::releaseLease)
        } finally {
            try {
                previous?.close(IllegalStateException("JdcrHybrid 已销毁"))
            } finally {
                engine.destroy()
            }
        }
    }

    private fun checkAvailable() {
        thread.checkCurrent()
        check(!isDestroyed) { "JdcrHybrid 已销毁" }
    }
}
