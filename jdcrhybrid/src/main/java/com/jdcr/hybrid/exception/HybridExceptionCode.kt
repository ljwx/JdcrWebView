package com.jdcr.hybrid.exception

internal sealed class HybridExceptionCode {

    object Hybrid : HybridExceptionCode() {
        val ALREADY_DESTROYED = Pair(40004, "Hybrid已销毁,无法再使用")
    }

}