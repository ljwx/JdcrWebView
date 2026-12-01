package com.jdcr.hybrid.adapter

import android.os.Looper
import android.util.Log
import com.jdcr.hybrid.Hybrid
import kotlinx.coroutines.Dispatchers

fun androidEnvironment(
    report: (Throwable) -> Unit = { Log.e("JdcrHybrid", "Hybrid operation failed", it) }
) = Hybrid.Environment(
    uiDispatcher = Dispatchers.Main.immediate,
    checkUiThread = {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Hybrid requires the main thread" }
    },
    report = report
)
