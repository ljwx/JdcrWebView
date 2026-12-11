package com.jdcr.hybrid.exception

internal inline fun checkState(
    condition: Boolean,
    onFailure: (IllegalStateException) -> Unit,
    message: () -> String,
): Boolean {
    if (condition) return true
    onFailure(IllegalStateException(message()))
    return false
}

