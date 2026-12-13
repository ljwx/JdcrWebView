package com.jdcr.hybrid.host

import com.jdcr.hybrid.engine.WebEngine
import com.jdcr.hybrid.router.JsRouter

interface HybridHost {
    val router: JsRouter? get() = null

    /**
     * 在替换现有宿主之前检查挂载条件。
     */
    fun checkAvailable(engine: WebEngine)

    /**
     * 判断两个宿主是否对应同一个挂载目标。
     */
    fun isSameTarget(other: HybridHost): Boolean

    /**
     * 挂载渲染引擎，并返回解除挂载的方法。
     */
    fun bind(engine: WebEngine, lease: HostLease): () -> Unit
}
