package com.jdcr.hybrid.core

import kotlinx.coroutines.CancellationException
import java.util.logging.Logger

/** 仅转换可恢复的同步异常，保留协程取消和 JVM 错误语义。 */
internal inline fun <T> hybridResult(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancel: CancellationException) {
    throw cancel
} catch (error: Exception) {
    Result.failure(error)
}

/** 非关键操作失败时记录位置和异常类型，避免把 URL、业务参数等写入日志。 */
internal inline fun bestEffort(operation: String, block: () -> Unit) {
    hybridResult(block).onFailure { warn(operation, it) }
}

internal fun warn(operation: String, error: Throwable) {
    Logger.getLogger("JdcrHybrid").warning("$operation 失败（${error.javaClass.simpleName}）")
}
