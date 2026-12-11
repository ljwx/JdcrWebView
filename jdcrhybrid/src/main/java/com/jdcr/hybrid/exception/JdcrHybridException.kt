package com.jdcr.hybrid.exception

class JdcrHybridException(
    val code: Int,
    message: String,
    throwable: Throwable?
) :
    Exception(message, throwable) {
}