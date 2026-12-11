package com.jdcr.hybrid

import android.content.Context
import android.content.MutableContextWrapper
import android.view.ViewGroup
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.jdcr.hybrid.engine.JdcrSystemWebEngine
import com.jdcr.hybrid.engine.JdcrWebEngine
import com.jdcr.hybrid.lease.HostLease
import com.jdcr.hybrid.log.JdcrHybridLog
import com.jdcr.hybrid.transport.JdcrJsCall
import com.jdcr.hybrid.transport.JdcrJsReply
import com.jdcr.hybrid.transport.JdcrJsRouter
import com.jdcr.hybrid.transport.JdcrJsTransport
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

class JdcrHybrid(context: Context, createComponents: ((Context) -> Components)? = null) {

    class Components(val engine: JdcrWebEngine, val transport: JdcrJsTransport?)

    private val appContext = context.applicationContext
    private val webContext = MutableContextWrapper(appContext)
    private val components =
        createComponents?.invoke(webContext) ?: Components(JdcrSystemWebEngine(webContext), null)
    private val webEngine = components.engine
    private val transport = components.transport
    private val webView = webEngine.view

    private val jsScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
                CoroutineExceptionHandler { _, error ->
                    JdcrHybridLog.e("JS 回包失败", error)
                }
    )
    private var jsRouter: JdcrJsRouter? = null

    private var currentLease: HostLease? = null

    private var destroyed: Boolean = false

    init {
        try {
            transport?.bind(::receiveJsCall)
        } catch (e: Exception) {
            //TODO
        }
    }

    private fun checkDestroyed(api: String) {
        check(!destroyed) { "hybrid已执行销毁,无法再执行:$api" }
    }

    @MainThread
    fun setJsRouter(router: JdcrJsRouter) {
        checkDestroyed("setJsRouter")
        jsRouter = router
        jsScope.coroutineContext.cancelChildren()
    }

    private fun receiveJsCall(jsCall: JdcrJsCall) {
        if (destroyed) return
        val router = jsRouter
        jsScope.launch {
            val result = router?.dispatch(jsCall.method, jsCall.payload)
                ?: JdcrJsReply.Failure("未设置js通信")
            ensureActive()
            JdcrHybridLog.d("收到js调用:$result")
            jsCall.reply?.invoke(result)
        }
    }

    private fun attach(container: ViewGroup) {
        webContext.baseContext = container.context
        try {
            container.addView(webView)
            JdcrHybridLog.i("已执行添加父布局:$container")
        } catch (e: Exception) {
            webContext.baseContext = appContext
            throw e
        }
    }

    internal fun isHostLeasedExisting(container: ViewGroup, lifecycle: Lifecycle): HostLease? {
        val hostLease = currentLease ?: return null
        if (webView.parent === container
            && hostLease.isOwnerLease(this)
            && hostLease.isBoundTo(lifecycle)
        ) {
            return hostLease
        }
        return null
    }

    private fun clearCurrentLease() {
        val previous = currentLease
        currentLease = null
        previous?.destroy()
        JdcrHybridLog.i("当前租约已被销毁:$previous")
    }

    private fun createNewLease(hostLifecycle: Lifecycle): HostLease {
        val lease = HostLease(this, hostLifecycle)
        currentLease = lease
        try {
            lease.observeHost()
            check(currentLease === lease && hostLifecycle.currentState != Lifecycle.State.DESTROYED)
            JdcrHybridLog.i("创建新的租约:$lease")
        } catch (e: Exception) {
            lease.release()
            JdcrHybridLog.e("挂载期间宿主已销毁", e)
        }
        return lease
    }

    @MainThread
    fun attachToContainer(container: ViewGroup, lifecycleOwner: LifecycleOwner): HostLease {
        checkDestroyed("attach")

        val lifecycle = lifecycleOwner.lifecycle
        check(lifecycle.currentState != Lifecycle.State.DESTROYED) { "宿主已销毁,无法添加父布局" }

        val existing = isHostLeasedExisting(container, lifecycle)
        if (existing != null) {
            JdcrHybridLog.i("hybrid已被当前容器租赁,直接返回当前租约")
            return existing
        } else {
            clearCurrentLease()
            detach()
            attach(container)
        }
        return createNewLease(lifecycle)
    }

    fun loadUrl(url: String) {
        checkDestroyed("loadUrl")
        webEngine.loadUrl(url)
    }

    private fun detach() {
        try {
            val parent = webView.parent as? ViewGroup ?: return
            JdcrHybridLog.i("将hybrid从容器剥离:$parent")
            parent.removeView(webView)
        } finally {
            webContext.baseContext = appContext
        }
    }

    internal fun releaseLease(lease: HostLease) {
        if (lease === currentLease) {
            clearCurrentLease()
            detach()
        }
    }

    fun end() {
        JdcrHybridLog.i("结束任务")
        jsRouter = null
        jsScope.coroutineContext.cancelChildren()
        clearCurrentLease()
        transport?.close()
        detach()
    }

    fun destroy() {
        JdcrHybridLog.i("销毁任务")
        if (destroyed) return
        destroyed = true
        end()
        webEngine.destroy()
    }

}