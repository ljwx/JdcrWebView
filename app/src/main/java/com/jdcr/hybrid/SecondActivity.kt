package com.jdcr.hybrid

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import com.jdcr.hybrid.lease.HostLease
import com.jdcr.jdcrwebview.R

class SecondActivity : ComponentActivity() {

    private lateinit var container1: FrameLayout
    private lateinit var container2: FrameLayout
    private lateinit var loadA: Button
    private lateinit var loadB: Button

    private var currentLease: HostLease? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_second)

        loadA = findViewById(R.id.load_a)
        loadB = findViewById(R.id.load_b)
        container1 = findViewById(R.id.web_container1)
        container2 = findViewById(R.id.web_container2)

        loadA.setOnClickListener {
            switchLease(true)
            MainActivity.SingleHybrid.loadUrl("file:///android_asset/editor.html")
        }
        loadB.setOnClickListener {
            switchLease(false)
            MainActivity.SingleHybrid.loadUrl("file:///android_asset/editor.html")
        }

    }

    fun switchLease(isContainer1: Boolean) {
        val previous = currentLease
        currentLease = null
        previous?.release()
        if (isContainer1) {
            currentLease = MainActivity.SingleHybrid.attachToContainer(container1, this)
            container1.visibility = View.VISIBLE
            container2.visibility = View.GONE
        } else {
            currentLease = MainActivity.SingleHybrid.attachToContainer(container2, this)
            container1.visibility = View.GONE
            container2.visibility = View.VISIBLE
        }
    }

}