package com.jdcr.hybrid

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jdcr.hybrid.android.AndroidHybridFactory
import com.jdcr.hybrid.bridge.JsReply
import com.jdcr.hybrid.compose.HybridView
import com.jdcr.hybrid.compose.rememberHybrid
import com.jdcr.hybrid.document.PageRequest
import com.jdcr.hybrid.jsmodule.editorModule
import com.jdcr.hybrid.router.JsModule
import com.jdcr.hybrid.router.JsRouter
import com.jdcr.hybrid.ui.theme.JdcrWebViewTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive

class ComposeEditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            JdcrWebViewTheme {
                Surface(Modifier.fillMaxSize()) { DraftEditor(onBack = ::finish) }
            }
        }
    }
}

@Composable
private fun DraftEditor(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var attempt by remember { mutableIntStateOf(0) }
    val initialized = remember(attempt) { CompletableDeferred<Unit>() }
    val factory = remember(context, initialized) {
        AndroidHybridFactory(context) { JsRouter(editorModule { initialized.complete(Unit) }) }
    }
    val hybrid = rememberHybrid(factory).getOrNull()
    var visible by remember(hybrid) { mutableStateOf(true) }
    var failed by remember(hybrid) { mutableStateOf(hybrid == null) }
    var ready by remember(hybrid) { mutableStateOf(false) }
    var title by remember(hybrid) { mutableStateOf<String?>(null) }
    val router = remember {
        JsRouter(JsModule("screen", mapOf("name" to { JsReply.Success(JsonPrimitive("Compose 编辑台")) })))
    }

    // 持有者始终在组合中。只有重新创建实例才加载，隐藏页面只释放本次租约。
    LaunchedEffect(hybrid) {
        if (hybrid == null) return@LaunchedEffect
        val document = hybrid.load(PageRequest(
            "https://appassets.androidplatform.net/assets/editor.html",
            bridgeEnable = true,
            allowedMethods = setOf("editor.ready", "editor.getContent", "screen.name")
        ))
        if (document.awaitReady()) {
            // H5 注册桥之后还要加载配置，另等编辑器就绪通知。文档提前结束时立即停止等待。
            val end = async { document.awaitEnd() }
            ready = withTimeoutOrNull(15_000) {
                select {
                    end.onAwait { false }
                    initialized.onAwait { true }
                }
            } == true
            if (ready) end.await() else end.cancel()
        }
        failed = true
    }

    Column(Modifier.safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack) { Text("返回") }
            if (failed) {
                TextButton(onClick = { attempt++ }) { Text("重新打开") }
            } else {
                TextButton(enabled = ready, onClick = { visible = !visible }) {
                    Text(if (visible) "隐藏编辑器" else "恢复编辑器")
                }
            }
        }
        Text(
            when {
                failed -> "编辑器已断开，请重新打开。"
                !ready -> "正在连接编辑器…"
                visible -> "修改标题，隐藏后读取标题，再恢复编辑器核对草稿。"
                else -> "编辑器已离开界面，草稿仍在当前会话中。返回将结束会话。"
            },
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium
        )
        if (hybrid != null && !failed) {
            if (visible) {
                HybridView(hybrid, Modifier.fillMaxSize(), router, onError = { failed = true })
            } else {
                val scope = rememberCoroutineScope()
                Button(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    onClick = {
                        scope.launch {
                            title = when (val reply = hybrid.callJsLatest("preview", "editor.title")) {
                                is JsReply.Success -> (reply.value as? JsonPrimitive)?.content.orEmpty().ifBlank { "（未填写）" }
                                is JsReply.Failure -> "读取失败 · ${reply.code}"
                            }
                        }
                    }
                ) { Text("离屏读取标题") }
                title?.let { Text(it, Modifier.padding(20.dp), style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}
