package com.jdcr.hybrid.lease

import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.log.JdcrHybridLog

class HostLease internal constructor(
    private var owner: JdcrHybrid?,
    private var lifecycle: Lifecycle?
) {

    private val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> {

            }

            Lifecycle.Event.ON_RESUME -> {

            }

            Lifecycle.Event.ON_DESTROY -> {
                JdcrHybridLog.i("监听到宿主销毁,自动释放租约:$lifecycle")
                release()
            }

            else -> Unit
        }

    }

    internal fun isOwnerLease(outside: JdcrHybrid): Boolean {
        return outside === owner
    }

    internal fun isBoundTo(lifecycle: Lifecycle): Boolean {
        return this.lifecycle === lifecycle
    }

    @MainThread
    internal fun observeHost() {
        JdcrHybridLog.i("开启宿主生命周期监听:$lifecycle")
        lifecycle?.addObserver(observer)
    }

    @MainThread
    fun release() {
        owner?.releaseLease(this)
    }

    internal fun destroy() {
        owner = null
        val previous = lifecycle
        lifecycle = null
        previous?.removeObserver(observer)
        JdcrHybridLog.i("租约已销毁:$this,$lifecycle")
    }

}