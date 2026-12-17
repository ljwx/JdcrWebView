package com.jdcr.hybrid.core

import com.jdcr.hybrid.JdcrHybrid

fun interface HybridFactory {
    /** 成功后由调用方持有实例，失败时工厂清理已经创建的资源。 */
    fun create(): Result<JdcrHybrid>
}
