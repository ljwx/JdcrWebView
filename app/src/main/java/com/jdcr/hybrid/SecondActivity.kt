package com.jdcr.hybrid

import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.jdcr.hybrid.host.HostLease
import com.jdcr.jdcrwebview.R

class SecondActivity : ComponentActivity() {
    companion object {
        const val OWNS_SESSION = "ownsSession"
    }

    private val id by lazy { intent.getStringExtra(DemoSession.ID) }
    private val first by lazy { host(R.id.web_container1, "B · 上方") }
    private val second by lazy { host(R.id.web_container2, "B · 下方") }
    private var lease: HostLease? = null
    private var upper = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (id == null) return finish()
        showLayout(R.layout.activity_second)
        onClick(R.id.load_a) { move(true) }
        onClick(R.id.load_b) { move(false) }
        onClick(R.id.back) { finish() }
        move(savedInstanceState?.getBoolean("upper") ?: true)
    }

    private fun move(top: Boolean) {
        val position = findViewById<TextView>(R.id.position)
        val session = DemoSession.obtain(id ?: return, applicationContext)
        val next = session.open()?.transfer(if (top) first else second)?.getOrNull()
        if (next == null) {
            position.text = "打开失败 · 点击移到上方或下方重试"
            return
        }
        lease = next
        upper = top
        position.text = if (top) "B · 正在上方编辑" else "B · 正在下方编辑"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("upper", upper)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        lease?.release()
        if (isFinishing && intent.getBooleanExtra(OWNS_SESSION, false)) id?.let(DemoSession::finish)
        super.onDestroy()
    }
}
