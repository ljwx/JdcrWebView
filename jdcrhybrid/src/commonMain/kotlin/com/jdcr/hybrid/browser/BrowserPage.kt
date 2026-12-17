package com.jdcr.hybrid.browser

import com.jdcr.hybrid.core.currentThreadIdentity

/**
 * 一个普通浏览标签持有一个原生视图。只在 UI 线程操作，由宿主安装导航和资源回调。
 * 不注入通信桥。地址校验、弹窗策略和历史保存由宿主负责。
 */
class BrowserPage<V : Any, R : Any> internal constructor(
    view: V,
    private val navigate: (V, R) -> Unit,
    private val refresh: (V) -> Unit,
    private val release: (V) -> Unit,
) {
    private val owner = currentThreadIdentity()
    private var current: V? = view

    /** 供宿主挂载和配置。销毁后不可再取得或使用旧视图。 */
    val view: V get() = checkNotNull(activeView()) { "浏览页已销毁" }

    /** 在原视图中加载，保留原生历史。迟到的加载与刷新在销毁后忽略。 */
    fun load(request: R) {
        activeView()?.let { navigate(it, request) }
    }

    fun reload() {
        activeView()?.let(refresh)
    }

    fun destroy() {
        val previous = activeView() ?: return
        current = null
        release(previous)
    }

    private fun activeView(): V? {
        check(currentThreadIdentity() === owner) { "请在创建浏览页的 UI 线程操作" }
        return current
    }
}
