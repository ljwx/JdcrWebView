package com.jdcr.hybrid.compose

import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jdcr.hybrid.android.host.AndroidHost
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.router.JsRouter

@Composable
internal actual fun rememberNativeHybridHost(modifier: Modifier, router: JsRouter?): HybridHost? {
    val owner = LocalLifecycleOwner.current
    var container by remember { mutableStateOf<FrameLayout?>(null) }
    AndroidView(
        factory = { context -> FrameLayout(context).also { container = it } },
        modifier = modifier,
        onRelease = { if (container === it) container = null },
    )
    return remember(container, owner, router) { container?.let { AndroidHost(it, owner, router) } }
}
