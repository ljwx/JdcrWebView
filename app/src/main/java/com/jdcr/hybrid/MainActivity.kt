package com.jdcr.hybrid

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.jdcr.hybrid.engine.JdcrSystemWebEngine
import com.jdcr.hybrid.jsAdapter.EditorJsInterfaceAdapter
import com.jdcr.hybrid.log.JdcrHybridLog
import com.jdcr.hybrid.transport.JdcrJsModule
import com.jdcr.hybrid.transport.JdcrJsReply
import com.jdcr.hybrid.transport.JdcrJsRouter
import com.jdcr.jdcrwebview.R
import kotlinx.serialization.json.JsonNull
import org.json.JSONException
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    companion object {
        lateinit var SingleHybrid: JdcrHybrid
    }

    private lateinit var container: FrameLayout
    private lateinit var startLoad: Button


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_demo)
        SingleHybrid = JdcrHybrid(this) {
            val engine = JdcrSystemWebEngine(this@MainActivity, { javaScriptEnabled = true })
            JdcrHybrid.Components(
                engine,
                EditorJsInterfaceAdapter(engine)
            )
        }
        startLoad = findViewById(R.id.start_load)
        container = findViewById(R.id.web_container)

        JdcrHybridLog.enable(true)

        SingleHybrid.setJsRouter(createRouter())

        SingleHybrid.attachToContainer(container, this)

        startLoad.setOnClickListener {
            SingleHybrid.loadUrl("file:///android_asset/editor.html")
        }
        findViewById<View>(R.id.jump).setOnClickListener {
            startActivity(Intent(this@MainActivity, SecondActivity::class.java))
        }
        findViewById<View>(R.id.jump_destroy).setOnClickListener {
            startActivity(Intent(this@MainActivity, SecondActivity::class.java))
            finish()
        }
    }

    fun createRouter(): JdcrJsRouter {
        return JdcrJsRouter(JdcrJsModule("test", mapOf("on" to { _ ->
            Toast.makeText(this@MainActivity, "加载结果", Toast.LENGTH_SHORT).show()
            JdcrJsReply.Success(JsonNull)
        })))
    }

    override fun onDestroy() {
        super.onDestroy()
    }
}
