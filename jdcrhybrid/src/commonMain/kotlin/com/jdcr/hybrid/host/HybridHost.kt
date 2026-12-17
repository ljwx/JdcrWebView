package com.jdcr.hybrid.host

import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.router.JsRouter

interface HybridHost {
    val router: JsRouter? get() = null

    /** 在旧宿主释放前确定本次挂载目标。不可用时返回 null，保留旧挂载。 */
    fun prepare(engine: WebEngine): HybridHost?

    /** 比较两次预检查确定的目标。 */
    fun isSameTarget(other: HybridHost): Boolean

    /** 绑定成功返回解绑函数。绑定中途失效时先回滚，再返回 null。 */
    fun bind(engine: WebEngine, lease: HostLease): (() -> Unit)?
}
