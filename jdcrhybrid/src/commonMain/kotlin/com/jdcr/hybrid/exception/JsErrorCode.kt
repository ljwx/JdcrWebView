package com.jdcr.hybrid.exception

object JsErrorCode {
    const val METHOD_NOT_FOUND = "40004"
    const val METHOD_REPLY_TIMEOUT = "50001"
    const val INNER_EXCEPTION = "50002"

    const val BRIDGE_CLOSED = "BRIDGE_CLOSED"
    const val BRIDGE_BUSY = "BRIDGE_BUSY"
    const val CALL_CANCELLED = "CALL_CANCELLED"
    const val HOST_UNAVAILABLE = "HOST_UNAVAILABLE"
    const val INVALID_JS_RESULT = "INVALID_JS_RESULT"
    const val INVALID_KEY = "INVALID_KEY"
    const val WRONG_THREAD = "WRONG_THREAD"
    const val BRIDGE_UNAVAILABLE = "BRIDGE_UNAVAILABLE"
    const val INVALID_METHOD = "INVALID_METHOD"
    const val JS_BRIDGE_DISABLED = "JS_BRIDGE_DISABLED"
    const val MESSAGE_TOO_LARGE = "MESSAGE_TOO_LARGE"
    const val METHOD_DENIED = "METHOD_DENIED"
    const val NO_DOCUMENT = "NO_DOCUMENT"
    const val REPLY_TOO_LARGE = "REPLY_TOO_LARGE"
    const val SEND_FAILED = "SEND_FAILED"
}
