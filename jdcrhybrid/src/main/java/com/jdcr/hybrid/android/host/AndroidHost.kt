package com.jdcr.hybrid.android.host

import android.os.Looper
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.android.engine.AndroidWebEngine
import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.router.JsRouter

/** 先用显式 owner，再查找 View 树。没有 owner 时由调用方管理活跃状态和释放。 */
class AndroidHost(
    private val container: ViewGroup,
    private val owner: LifecycleOwner? = null,
    override val router: JsRouter? = null
) : HybridHost {
    constructor(container: ViewGroup, router: JsRouter) : this(container, null, router)

    override fun prepare(engine: WebEngine): AndroidHost {
        check(Looper.myLooper() == Looper.getMainLooper()) { "请在主线程挂载" }
        require(engine is AndroidWebEngine) { "需要 AndroidWebEngine" }
        check(container.childCount == 0 || container.childCount == 1 && container.getChildAt(0) === engine.view) {
            "请使用独立的空容器挂载 WebView"
        }
        val resolved = owner ?: container.findViewTreeLifecycleOwner()
        check(resolved?.lifecycle?.currentState != Lifecycle.State.DESTROYED) { "宿主已销毁" }
        // 不修改可复用的宿主描述，旧租约继续使用绑定时的 owner。
        return if (resolved === owner) this else AndroidHost(container, resolved, router)
    }

    override fun isSameTarget(other: HybridHost): Boolean =
        other is AndroidHost && container === other.container &&
            owner === other.owner && router === other.router

    override fun bind(engine: WebEngine, lease: HostLease): (() -> Unit)? {
        if (engine !is AndroidWebEngine) return null
        val view = engine.view
        val lifecycle = owner?.lifecycle
        // 释放旧租约时业务回调可能已更改目标。
        if (view.parent != null || container.childCount != 0 ||
            lifecycle?.currentState == Lifecycle.State.DESTROYED
        ) return null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> lease.setActive(true)
                Lifecycle.Event.ON_STOP -> lease.setActive(false)
                Lifecycle.Event.ON_DESTROY -> lease.release()
                else -> Unit
            }
        }
        val unbind = {
            try {
                lifecycle?.removeObserver(observer)
                if (view.parent === container) container.removeView(view)
            } finally {
                engine.clearHostContext()
            }
        }
        try {
            engine.bindHostContext(container.context)
            container.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            lifecycle?.addObserver(observer)
            check(lifecycle?.currentState != Lifecycle.State.DESTROYED && view.parent === container) {
                "挂载过程中目标已失效"
            }
            lease.setActive(lifecycle == null || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            return unbind
        } catch (error: Throwable) {
            unbind()
            throw error
        }
    }
}

/** 重复挂载同一目标时复用租约。目标不可用或已有其他挂载时返回失败原因。 */
fun JdcrHybrid.attach(
    container: ViewGroup,
    router: JsRouter? = null,
    lifecycleOwner: LifecycleOwner? = null
): Result<HostLease> = attach(AndroidHost(container, lifecycleOwner, router))

/** 转移当前网页，保留文档。无生命周期时请主动释放租约。 */
fun JdcrHybrid.transfer(
    container: ViewGroup,
    router: JsRouter? = null,
    lifecycleOwner: LifecycleOwner? = null
): Result<HostLease> = transfer(AndroidHost(container, lifecycleOwner, router))
