package com.jdcr.hybrid.jsmodule

import com.jdcr.hybrid.router.JsHandler
import com.jdcr.hybrid.router.JsModule

/** 接入真实相机时，把宿主注册的拍照操作传进来，随 AndroidHost 一起释放。 */
class CameraModule(private val capture: JsHandler, private val rotation: JsHandler) {
    fun create() = JsModule("camera", mapOf("capture" to capture, "rotation" to rotation))
}
