package com.jdcr.hybrid

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.jdcr.hybrid.android.bridge.BridgeMode
import com.jdcr.hybrid.android.bridge.WebMessageTransport
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.document.Document
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.host.HostLease
import com.jdcr.jdcrwebview.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var id: String
    private lateinit var session: DemoSession
    private val target by lazy { host(R.id.web_container, "A · 编辑台") }
    private var lease: HostLease? = null
    private var waiter: Job? = null
    private var handedOff = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showLayout(R.layout.activity_demo)
        id = savedInstanceState?.getString(DemoSession.ID) ?: UUID.randomUUID().toString()
        session = DemoSession.obtain(id, applicationContext)
        val toggle = findViewById<Switch>(R.id.preload)
        val selector = findViewById<Button>(R.id.channel)
        val modes = BridgeMode.values()
            .filter { it != BridgeMode.WEB_MESSAGE || WebMessageTransport.isSupported() }

        fun updateChannel() {
            selector.text = when (session.mode) {
                BridgeMode.AUTO -> "通信方式 · 自动选择"
                BridgeMode.WEB_MESSAGE -> "通信方式 · WebMessage"
                BridgeMode.JS_INTERFACE -> "通信方式 · JSInterface"
            }
        }
        updateChannel()
        selector.setOnClickListener {
            session.select(modes[(modes.indexOf(session.mode) + 1) % modes.size])
            updateChannel()
            prepare(toggle.isChecked)
        }
        toggle.isChecked = session.enabled
        toggle.setOnCheckedChangeListener { _, enabled -> prepare(enabled) }
        if (session.hybrid == null) prepare(toggle.isChecked)
        lifecycleScope.launch {
            session.status.collect { findViewById<TextView>(R.id.status).text = it }
        }
        onClick(R.id.start_load) { mount() }
        onClick(R.id.reset) {
            waiter?.cancel()
            session.reset()
            prepare(toggle.isChecked)
            render()
        }
        onClick(R.id.reload) { mount(session.editor) }
        onClick(R.id.plain) { mount(session.plain) }
        onClick(R.id.send_event) { sendEvent() }
        onClick(R.id.read_title) { readTitle() }
        onClick(R.id.jump) { jump(false) }
        onClick(R.id.jump_destroy) { jump(true) }
        render()
    }

    override fun onResume() {
        super.onResume()
        if (session.hybrid != null && !handedOff) mount()
    }

    private fun prepare(enabled: Boolean) {
        waiter?.cancel()
        try {
            session.prepare(enabled)
        } catch (error: Exception) {
            session.status.value = "预加载失败 · 打开时重试（${error.message}）"
            return
        }
        val prepared = session.prepared ?: return
        waiter = lifecycleScope.launch {
            prepared.awaitEnd()
            if (session.prepared === prepared) session.status.value =
                "预加载已失效 · 打开时重新加载"
        }
    }

    /** 只换宿主时保留原文档。显式换页时，新引擎直接加载目标页。 */
    private fun mount(request: PageRequest? = null) {
        val current = session.hybrid?.takeUnless { it.isDestroyed }
        try {
            val hybrid = current ?: session.open(request ?: session.editor)
            lease = hybrid.transfer(target)
            if (request != null && current != null) {
                hybrid.load(request)
                session.status.value = if (request.bridgeEnable) "重新加载编辑器" else "打开普通页"
            }
            watch(hybrid.document)
        } catch (error: Exception) {
            session.status.value = "打开失败 · 请重试（${error.message}）"
        }
        render()
    }

    private fun watch(document: Document?) {
        waiter?.cancel()
        waiter = lifecycleScope.launch {
            try {
                checkNotNull(document) { "文档已失效" }.awaitReady()
                if (!document.request.bridgeEnable) session.status.value = "普通页已加载 · 桥已关闭"
                document.awaitEnd()
                if (session.hybrid?.document == null) {
                    session.status.value = "文档已失效 · 请重载"
                    render()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                session.status.value = "加载失败 · 点击重载重试"
                render()
            }
        }
    }

    private fun render() {
        val active = session.hybrid != null
        val bridged = session.hybrid?.document?.request?.bridgeEnable == true
        findViewById<View>(R.id.preload).isEnabled = !active
        findViewById<View>(R.id.welcome).visibility = if (active) View.GONE else View.VISIBLE
        findViewById<View>(R.id.actions).visibility = if (active) View.VISIBLE else View.GONE
        findViewById<View>(R.id.reset).isEnabled = active
        findViewById<Button>(R.id.read_title).isEnabled = bridged
        findViewById<Button>(R.id.send_event).isEnabled = bridged
    }

    private fun sendEvent() {
        val hybrid = session.hybrid?.takeUnless { it.isDestroyed } ?: return toast("请重载")
        val sent = hybrid.emitEvent("editor.message", buildJsonObject {
            put("sequence", ++session.sequence)
            put("text", "来自 Android 的问候")
            put("sentAt", System.currentTimeMillis())
        })
        if (!sent) toast("桥还没就绪，请稍后再试")
    }

    private fun readTitle() {
        val current = lease?.takeUnless { it.isReleased } ?: return toast("请重载")
        lifecycleScope.launch {
            try {
                when (val result = current.callJs("editor.title")) {
                    is JsReply.Success -> toast("网页标题 ${result.value}")
                    is JsReply.Failure -> toast(result.message ?: result.code)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                toast(error.message ?: "读取失败")
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun jump(finishSource: Boolean) {
        startActivity(
            Intent(this, SecondActivity::class.java)
                .putExtra(DemoSession.ID, id)
                .putExtra(SecondActivity.OWNS_SESSION, finishSource)
        )
        if (finishSource) {
            handedOff = true
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(DemoSession.ID, id)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        lease?.release()
        if (isFinishing && !handedOff) DemoSession.finish(id)
        super.onDestroy()
    }
}
