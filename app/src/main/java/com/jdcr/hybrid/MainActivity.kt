package com.jdcr.hybrid

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.jdcr.hybrid.adapter.host.AndroidHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var retry: Button
    private lateinit var container: FrameLayout
    private lateinit var hybrid: Hybrid
    private var lease: HostLease? = null
    private var loading: Job? = null
    private var baiduTime: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_demo)
        val root = findViewById<View>(R.id.demo_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        status = findViewById(R.id.status)
        action = findViewById(R.id.primary)
        retry = findViewById(R.id.retry)
        container = findViewById(R.id.search_container)
        startDemo()
    }

    private fun startDemo() {
        loading?.cancel()
        if (::hybrid.isInitialized) hybrid.close()
        hybrid = DemoPages(applicationContext, ::rendererGone).hybrid
        lease = null
        baiduTime = null
        container.visibility = View.GONE
        setAction("打开搜索页", ::openSearch)
        // ① 还在首页，WebView 已离屏访问百度。
        loadSite(DemoPages.BAIDU)
    }

    private fun openSearch() {
        container.visibility = View.VISIBLE
        // ② 只挂载，无论已完成还是正在加载，都不会再请求一次百度。
        lease = hybrid.attach(AndroidHost(this, container, this))
        status.text = baiduTime?.let { "百度已预加载 · ${it} ms" } ?: status.text
        setAction("下一步 · Bing") { loadSite(DemoPages.BING) }
    }

    private fun loadSite(page: Hybrid.PageRequest) {
        loading?.cancel()
        val isBaidu = page == DemoPages.BAIDU
        val site = if (isBaidu) "百度" else "Bing"
        val offscreen = isBaidu && lease == null
        val start = SystemClock.elapsedRealtime()
        status.text = if (offscreen) "正在离屏预加载百度…" else "正在加载${site}…"
        retry.visibility = View.GONE
        if (!isBaidu) action.isEnabled = false

        loading = lifecycleScope.launch {
            try {
                if (offscreen) {
                    hybrid.preload(page, timeoutMs = 32_000)
                } else {
                    // ③ 下一步在当前挂载、当前 WebView 内导航。
                    hybrid.load(page).awaitReady(timeoutMs = 32_000)
                }
                val elapsed = SystemClock.elapsedRealtime() - start
                if (offscreen) baiduTime = elapsed
                val label = when {
                    offscreen && lease == null -> "百度预加载完成"
                    offscreen -> "百度加载完成（从预加载开始）"
                    else -> "${site}加载完成"
                }
                status.text = "$label · $elapsed ms"
                if (!isBaidu) setAction("重新演示", ::startDemo)
            } catch (error: TimeoutCancellationException) {
                loadFailed(page, site, "连接超时")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                loadFailed(page, site, if (error.message == "STARTUP_TIMEOUT") "连接超时" else error.localizedMessage.orEmpty())
            }
        }
    }

    private fun loadFailed(page: Hybrid.PageRequest, site: String, reason: String) {
        status.text = "${site}加载失败 · $reason"
        retry.text = "重试${site}"
        retry.visibility = View.VISIBLE
        retry.setOnClickListener { loadSite(page) }
        if (page == DemoPages.BING) setAction("重新演示", ::startDemo)
    }

    private fun rendererGone() {
        loading?.cancel()
        lease = null
        container.visibility = View.GONE
        retry.visibility = View.GONE
        status.text = "网页进程已退出"
        setAction("重新演示", ::startDemo)
    }

    private fun setAction(label: String, click: () -> Unit) {
        action.text = label
        action.isEnabled = true
        action.setOnClickListener { click() }
    }

    override fun onDestroy() {
        loading?.cancel()
        hybrid.close()
        super.onDestroy()
    }
}
