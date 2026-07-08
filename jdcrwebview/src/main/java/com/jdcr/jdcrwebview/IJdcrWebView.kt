package com.jdcr.jdcrwebview

import com.jdcr.jdcrwebview.bridge.BridgeEngine
import com.jdcr.jdcrwebview.bridge.BridgePlugin

/**
 * 对外暴露的 WebView + Bridge 能力契约。业务只依赖此接口,不感知底层 transport 与 WebView 细节。
 */
interface IJdcrWebView {

    /** 调度核心,如需自定义 codec / 事件可直接操作。 */
    val engine: BridgeEngine

    /** 注册一个业务能力插件。 */
    fun register(plugin: BridgePlugin): IJdcrWebView

    /** 移除某 namespace 的插件。 */
    fun unregister(namespace: String)

    /** Native 主动向 H5 广播事件。 */
    fun postEvent(event: String, payload: Any? = null)

    /** 加载 URL。 */
    fun load(url: String)

    /** 释放 WebView 与 bridge 资源。 */
    fun destroy()
}
