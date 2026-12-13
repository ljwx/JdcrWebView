package com.jdcr.hybrid.android.host

import android.os.Looper
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.jdcr.hybrid.android.engine.AndroidWebEngine
import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.router.JsRouter

/** Fragment 传 viewLifecycleOwner。依赖本次 UI 的方法放入这里的 router。 */
class AndroidHost(
    private val container: ViewGroup,
    private val owner: LifecycleOwner,
    override val router: JsRouter? = null
) : HybridHost {
    override fun checkAvailable(engine: WebEngine) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "请在主线程挂载" }
        require(engine is AndroidWebEngine) { "需要 AndroidWebEngine" }
        check(owner.lifecycle.currentState != Lifecycle.State.DESTROYED) { "宿主已销毁" }
        check(container.childCount == 0 || container.childCount == 1 && container.getChildAt(0) === engine.view) {
            "请使用独立的空容器挂载 WebView"
        }
    }

    override fun isSameTarget(other: HybridHost): Boolean {
        return other is AndroidHost && container === other.container &&
                owner === other.owner && router === other.router
    }

    override fun bind(engine: WebEngine, lease: HostLease): () -> Unit {
        require(engine is AndroidWebEngine)
        val view = engine.view
        val lifecycle = owner.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> lease.setActive(true)
                Lifecycle.Event.ON_STOP -> lease.setActive(false)
                Lifecycle.Event.ON_DESTROY -> lease.release()
                else -> Unit
            }
        }
        val unbind = {
            lifecycle.removeObserver(observer)
            if (view.parent === container) container.removeView(view)
            engine.clearHostContext()
        }
        try {
            check(view.parent == null) { "引擎仍挂在其他容器中" }
            engine.bindHostContext(container.context)
            container.addView(
                view,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            lifecycle.addObserver(observer)
            check(lifecycle.currentState != Lifecycle.State.DESTROYED) { "宿主已销毁" }
            lease.setActive(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            return unbind
        } catch (error: Throwable) {
            unbind()
            throw error
        }
    }
}
