package com.jdcr.hybrid.bridge

import com.jdcr.hybrid.android.bridge.BridgeMode
import com.jdcr.hybrid.android.bridge.TrustedOrigin
import org.junit.Assert.*
import org.junit.Test

class AndroidBridgePolicyTest {
    @Test
    fun noImplicitDowngradeForRequiredWebMessage() {
        assertEquals(BridgeMode.WEB_MESSAGE, BridgeMode.AUTO.forLocalAssets(true))
        assertEquals(BridgeMode.JS_INTERFACE, BridgeMode.AUTO.forLocalAssets(false))
        assertTrue(runCatching { BridgeMode.WEB_MESSAGE.forLocalAssets(false) }.isFailure)
        assertEquals(BridgeMode.JS_INTERFACE, BridgeMode.JS_INTERFACE.forLocalAssets(true))
    }

    @Test
    fun originRequiresExactSchemeHostAndPort() {
        val origin = TrustedOrigin("https://editor.example:443")
        assertTrue(origin.matches("https://EDITOR.example/"))
        listOf(
            "*",
            "null",
            "http://editor.example",
            "https://*.example",
            "https://editor.example:8443",
            "https://editor.example.evil.net",
            "https://user@editor.example",
            "https://editor.example/a"
        ).forEach { assertFalse(it, origin.matches(it)) }
        assertTrue(runCatching { TrustedOrigin("*") }.isFailure)
    }
}
