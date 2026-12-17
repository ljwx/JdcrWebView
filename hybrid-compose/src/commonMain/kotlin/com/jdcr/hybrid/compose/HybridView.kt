package com.jdcr.hybrid.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.core.HybridFactory
import com.jdcr.hybrid.host.HostLease
import com.jdcr.hybrid.host.HybridHost
import com.jdcr.hybrid.router.JsRouter
import kotlin.coroutines.cancellation.CancellationException

/** 由当前组合持有。更换工厂或离开组合时销毁，创建失败会保留失败结果，直至工厂变化。 */
@Composable
fun rememberHybrid(factory: HybridFactory): Result<JdcrHybrid> =
    remember(factory) { HybridOwner(createHybrid(factory)) }.result

// 组合在提交前被放弃时也要回收已经创建的原生引擎。
private class HybridOwner(val result: Result<JdcrHybrid>) : RememberObserver {
    override fun onRemembered() = Unit
    override fun onForgotten() { result.getOrNull()?.destroy() }
    override fun onAbandoned() { result.getOrNull()?.destroy() }
}

/**
 * 仅挂载 [hybrid]，页面加载和实例销毁由其持有者负责。
 * 已有其他宿主时通过 [onError] 返回挂载失败，不抢占。替换 [router] 会更新租约。
 * [onAttached] 只表示宿主已绑定，网页是否可用请观察文档的 awaitReady()。
 */
@Composable
fun HybridView(
    hybrid: JdcrHybrid,
    modifier: Modifier = Modifier,
    router: JsRouter? = null,
    onAttached: (HostLease) -> Unit = {},
    onError: (Throwable) -> Unit = {},
) {
    val attached by rememberUpdatedState(onAttached)
    val failed by rememberUpdatedState(onError)
    val host = rememberNativeHybridHost(modifier, router) ?: return
    DisposableEffect(hybrid, host) {
        val lease = notifyAttachment(hybrid.attach(host), attached, failed)
        onDispose { lease?.release() }
    }
}

@Composable
internal expect fun rememberNativeHybridHost(modifier: Modifier, router: JsRouter?): HybridHost?

internal fun createHybrid(factory: HybridFactory): Result<JdcrHybrid> = try {
    factory.create()
} catch (cancel: CancellationException) {
    throw cancel
} catch (failure: Exception) {
    Result.failure(failure)
}

internal fun notifyAttachment(
    result: Result<HostLease>,
    attached: (HostLease) -> Unit,
    failed: (Throwable) -> Unit,
): HostLease? {
    val lease = result.getOrElse {
        reportAttachmentError(it, failed)
        return null
    }
    try {
        attached(lease)
        return lease
    } catch (error: Throwable) {
        lease.release()
        if (error !is Exception || error is CancellationException) throw error
        reportAttachmentError(error, failed)
        return null
    }
}

private fun reportAttachmentError(failure: Throwable, failed: (Throwable) -> Unit) {
    try {
        failed(failure)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        println("HybridView onError failed (${error::class.simpleName})")
    }
}
