@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.jdcr.hybrid.ios

import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.router.JsRouter
import platform.Foundation.NSThread
import platform.UIKit.*

internal fun checkMain() = check(NSThread.isMainThread) { "请在 iOS 主线程操作 Hybrid" }

internal fun UIView.mount(child: UIView) {
    child.setFrame(bounds)
    child.autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
    addSubview(child)
}

/** 自定义 WKWebView 或现有编辑器提供一个稳定的根视图。引擎持有并管理其内部网页。 */
interface IosViewEngine : WebEngine {
    val view: UIView
}

/** 需要独占的空容器。绑定即激活，宿主负责在可见性变化时设置租约活跃状态并在离开时释放。 */
class IosHost(
    private val container: UIView,
    override val router: JsRouter? = null
) : HybridHost {
    override fun prepare(engine: WebEngine): IosHost {
        checkMain()
        require(engine is IosViewEngine) { "需要 IosViewEngine 后端" }
        check(container.subviews.isEmpty() || container.subviews.singleOrNull() === engine.view) {
            "请使用独立的空容器挂载 WKWebView"
        }
        return this
    }

    override fun isSameTarget(other: HybridHost): Boolean =
        other is IosHost && container === other.container && router === other.router

    override fun bind(engine: WebEngine, lease: HostLease): (() -> Unit)? {
        checkMain()
        if (engine !is IosViewEngine || engine.view.superview != null || container.subviews.isNotEmpty()) return null
        val view = engine.view
        val unbind = { if (view.superview === container) view.removeFromSuperview() }
        try {
            container.mount(view)
            check(view.superview === container && !lease.isReleased) { "挂载过程中目标已失效" }
            lease.setActive(true)
            return unbind
        } catch (failure: Throwable) {
            unbind()
            throw failure
        }
    }
}
