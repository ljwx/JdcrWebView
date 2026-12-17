package com.jdcr.hybrid.core

import platform.Foundation.NSThread

internal actual fun currentThreadIdentity(): Any = NSThread.currentThread

internal actual fun warn(operation: String, error: Throwable) {
    println("JdcrHybrid $operation 失败（${error::class.simpleName}）")
}
