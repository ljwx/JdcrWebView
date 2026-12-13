package com.jdcr.hybrid.android.bridge

/** AUTO 仅在本地可信页面允许降级。 */
enum class BridgeMode {
    AUTO, WEB_MESSAGE, JS_INTERFACE;

    internal fun forLocalAssets(supported: Boolean): BridgeMode = when (this) {
        AUTO -> if (supported) WEB_MESSAGE else JS_INTERFACE
        WEB_MESSAGE -> {
            check(supported) { "当前 WebView 不支持 WebMessageListener" }
            WEB_MESSAGE
        }

        JS_INTERFACE -> JS_INTERFACE
    }
}
