package com.jdcr.hybrid.android

import org.junit.Assert.assertEquals
import org.junit.Test

class UserAgentTest {
    @Test
    fun preservesDefaultAndAppendsCompleteSuffixOnlyOnce() {
        val base = "Mozilla/5.0 Android"
        val suffix = "Mobile_Lunar/5.3.4 lunar2-turtle CMWoodIde/3.29.1"
        assertEquals(base, appendUserAgentSuffix(base, "  "))
        val full = appendUserAgentSuffix(base, " $suffix ")
        assertEquals("$base $suffix", full)
        assertEquals(full, appendUserAgentSuffix(full, suffix))
        assertEquals("MyApp/1 App/1", appendUserAgentSuffix("MyApp/1", "App/1"))
    }
}
