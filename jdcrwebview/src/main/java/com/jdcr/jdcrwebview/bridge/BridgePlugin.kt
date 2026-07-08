package com.jdcr.jdcrwebview.bridge

/**
 * 回执器。插件处理完成后通过它把结果回传给 H5,支持同步 / 异步(线程、协程、RxJava 均可)。
 * 同一个请求只允许回执一次,重复回执会被 [BridgeEngine] 忽略。
 */
fun interface BridgeResponder {
    fun respond(response: BridgeResponse)
}

/** [BridgeResponder] 的便捷扩展。 */
fun BridgeResponder.success(id: String, body: Any? = null) =
    respond(BridgeResponse.ok(id, body))

fun BridgeResponder.failure(
    id: String,
    status: Int = BridgeStatus.ERROR,
    message: String? = null,
) = respond(BridgeResponse.error(id, status, message))

/**
 * 业务能力插件。每个插件负责一个 namespace(如 "device"、"audio"),
 * 业务方只需实现该接口并 register 到 [BridgeEngine],不感知底层 transport。
 */
interface BridgePlugin {

    /** 命名空间,例如 "device"。方法名约定为 "$namespace.xxx"。 */
    val namespace: String

    /** 是否能处理该方法,默认按 namespace 前缀匹配。 */
    fun canHandle(method: String): Boolean =
        method == namespace || method.startsWith("$namespace.")

    /**
     * 处理一次请求。可同步或异步:处理完成后调用 [responder] 回执。
     * 抛出的异常会被 [BridgeEngine] 捕获并转为错误回执。
     */
    fun handle(request: BridgeRequest, responder: BridgeResponder)

    /** WebView / 页面销毁时回调,用于释放插件持有的资源。 */
    fun onRelease() {}
}
