package com.jdcr.jdcrwebview.bridge

import org.json.JSONObject

/**
 * Bridge 协议中的状态码。约定 [OK] 为成功,其余为错误。
 * H5 侧据此决定 resolve / reject。
 */
object BridgeStatus {
    const val OK = 0
    const val BAD_REQUEST = 400
    const val TIMEOUT = 408
    const val NOT_FOUND = 404
    const val ERROR = 500
}

/**
 * H5 → Native 的一次调用请求。
 *
 * @param id     调用唯一 id,由 H5 生成,用于回执匹配。
 * @param method 完整方法名,形如 "device.getInfo"。
 * @param params 调用参数,可能为 null。
 */
data class BridgeRequest(
    val id: String,
    val method: String,
    val params: JSONObject?,
) {
    /** namespace 部分,例如 "device.getInfo" -> "device"。 */
    val namespace: String
        get() = method.substringBefore('.', method)

    /** namespace 之后的动作名,例如 "device.getInfo" -> "getInfo"。 */
    val action: String
        get() = method.substringAfter('.', method)
}

/**
 * Native → H5 的一次调用回执。
 *
 * @param id      与 [BridgeRequest.id] 对应。
 * @param status  见 [BridgeStatus]。
 * @param body    成功时返回给 H5 的数据,可为 JSONObject / 基本类型 / null。
 * @param message 错误描述,成功时可为 null。
 */
data class BridgeResponse(
    val id: String,
    val status: Int,
    val body: Any? = null,
    val message: String? = null,
) {
    val isSuccess: Boolean get() = status == BridgeStatus.OK

    companion object {
        fun ok(id: String, body: Any? = null) = BridgeResponse(id, BridgeStatus.OK, body)

        fun error(
            id: String,
            status: Int = BridgeStatus.ERROR,
            message: String? = null,
        ) = BridgeResponse(id, status, message = message)
    }
}
