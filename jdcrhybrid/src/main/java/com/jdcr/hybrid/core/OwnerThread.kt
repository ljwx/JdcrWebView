package com.jdcr.hybrid.core

/** Android 工厂在主线程创建实例。自定义后端和测试也必须在各自的创建线程串行操作。 */
internal class OwnerThread {
    private val owner = Thread.currentThread()

    fun checkCurrent() {
        check(Thread.currentThread() === owner) { "请在创建实例的 UI 线程操作" }
    }
}
