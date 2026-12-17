package com.jdcr.hybrid.core

import java.util.logging.Logger

internal actual fun currentThreadIdentity(): Any = Thread.currentThread()

internal actual fun warn(operation: String, error: Throwable) {
    Logger.getLogger("JdcrHybrid").warning("$operation 失败（${error.javaClass.simpleName}）")
}
