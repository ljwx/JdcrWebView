package com.jdcr.hybrid.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.ios.IosHost
import com.jdcr.hybrid.router.JsRouter
import platform.UIKit.UIView

@Composable
internal actual fun rememberNativeHybridHost(modifier: Modifier, router: JsRouter?): HybridHost? {
    var container by remember { mutableStateOf<UIView?>(null) }
    UIKitView(
        factory = { UIView().also { container = it } },
        modifier = modifier,
        onRelease = { if (container === it) container = null },
        properties = UIKitInteropProperties(isNativeAccessibilityEnabled = true),
    )
    return remember(container, router) { container?.let { IosHost(it, router) } }
}
