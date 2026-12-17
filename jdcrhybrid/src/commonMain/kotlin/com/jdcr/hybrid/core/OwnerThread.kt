package com.jdcr.hybrid.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.EmptyCoroutineContext

/** Android 工厂在主线程创建实例。自定义后端和测试也必须在各自的创建线程串行操作。 */
internal class OwnerThread(val dispatcher: CoroutineDispatcher) {
    private val owner = currentThreadIdentity()

    val isCurrent: Boolean get() = currentThreadIdentity() === owner

    /** 同线程回调保持原来的同步顺序，只有后台回调需要投递。 */
    fun dispatch(action: () -> Unit) {
        if (isCurrent) return action()
        bestEffort("投递后台回调") {
            dispatcher.dispatch(EmptyCoroutineContext) {
                if (isCurrent) action() else warn("回调调度器未返回创建线程", IllegalStateException())
            }
        }
    }

    fun checkCurrent() {
        check(isCurrent) { "请在创建实例的 UI 线程操作" }
    }
}

internal expect fun currentThreadIdentity(): Any
