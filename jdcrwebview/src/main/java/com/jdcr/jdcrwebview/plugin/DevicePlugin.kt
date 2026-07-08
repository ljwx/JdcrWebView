package com.jdcr.jdcrwebview.plugin

import android.os.Build
import com.jdcr.jdcrwebview.bridge.BridgePlugin
import com.jdcr.jdcrwebview.bridge.BridgeRequest
import com.jdcr.jdcrwebview.bridge.BridgeResponder
import com.jdcr.jdcrwebview.bridge.BridgeStatus
import com.jdcr.jdcrwebview.bridge.failure
import com.jdcr.jdcrwebview.bridge.success
import org.json.JSONObject

/**
 * 示例插件:演示如何实现一个 namespace。业务方照此模式实现自己的插件即可。
 *
 * H5 侧:
 * ```
 * const info = await window.NativeBridge.invoke('device.getInfo')
 * const sum  = await window.NativeBridge.invoke('device.echo', { text: 'hi' })
 * ```
 */
class DevicePlugin : BridgePlugin {

    override val namespace: String = "device"

    override fun handle(request: BridgeRequest, responder: BridgeResponder) {
        when (request.action) {
            "getInfo" -> responder.success(
                request.id,
                JSONObject().apply {
                    put("brand", Build.BRAND)
                    put("model", Build.MODEL)
                    put("sdkInt", Build.VERSION.SDK_INT)
                    put("osVersion", Build.VERSION.RELEASE)
                },
            )

            "echo" -> {
                val text = request.params?.optString("text").orEmpty()
                responder.success(request.id, JSONObject().put("echo", text))
            }

            else -> responder.failure(
                request.id,
                BridgeStatus.NOT_FOUND,
                "unknown method: ${request.method}",
            )
        }
    }
}
