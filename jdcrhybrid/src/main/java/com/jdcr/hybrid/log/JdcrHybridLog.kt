package com.jdcr.hybrid.log

import com.jdcr.jdcrlog.JdcrLogBase

object JdcrHybridLog : JdcrLogBase() {

    init {
        setDefaultTag("hybrid")
    }

}