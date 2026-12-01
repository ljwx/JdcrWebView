package com.jdcr.hybrid.adapter.host

import android.content.Context
import android.os.Looper
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.jdcr.hybrid.HostLease
import com.jdcr.hybrid.HostUi
import com.jdcr.hybrid.HybridHost

class AndroidHost(
    val context: Context,
    val container: ViewGroup,
    private val owner: LifecycleOwner,
    override val ui: HostUi? = null
) : HybridHost {

    private var lease: HostLease? = null
    private var pageVisible = true

    fun setPageVisible(value: Boolean) {
        checkMain()
        pageVisible = value
        update()
    }

    private fun update() {
        val resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        lease?.setVisible(pageVisible && resumed)
    }

    override fun bind(lease: HostLease): () -> Unit {
        checkMain()
        check(this.lease == null)
        check(owner.lifecycle.currentState != Lifecycle.State.DESTROYED)

        this.lease = lease

        val observer = LifecycleEventObserver { _, event ->
            if (this.lease === lease) {
                if (event == Lifecycle.Event.ON_DESTROY) {
                    lease.close()
                } else {
                    update()
                }
            }
        }

        try {
            owner.lifecycle.addObserver(observer)
            update()
        } catch (error: Exception) {
            this.lease = null
            owner.lifecycle.removeObserver(observer)
            throw error
        }

        return {
            checkMain()
            if (this.lease === lease) {
                this.lease = null
                owner.lifecycle.removeObserver(observer)
            }
        }

    }

    private fun checkMain() {
        check(Looper.myLooper() == Looper.getMainLooper())
    }
}