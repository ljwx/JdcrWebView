package com.jdcr.hybrid.document

data class PageRequest(
    val url: String,
    val bridgeEnable: Boolean = false,
    val startupTimeoutMs: Long = 30_000,
    val allowedMethods: Set<String>? = null
) {
    internal fun validate() {
        require(url.isNotBlank()) { "网页地址不能为空" }
        require(startupTimeoutMs > 0) { "启动超时必须大于 0" }
    }
}
