package com.jdcr.hybrid.core

import com.jdcr.hybrid.JdcrHybrid

fun interface HybridFactory {
    fun create(): JdcrHybrid
}
