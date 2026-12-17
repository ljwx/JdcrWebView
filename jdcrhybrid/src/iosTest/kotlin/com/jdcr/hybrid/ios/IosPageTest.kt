package com.jdcr.hybrid.ios

import platform.Foundation.NSURL
import kotlin.test.*

class IosPageTest {
    @Test fun entryMustMatchIncludingPathAndQuery() {
        val url = "https://editor.example/index.html?mode=edit"
        val page = IosPage(requireNotNull(NSURL.URLWithString(url)))
        assertTrue(page.matches(NSURL.URLWithString(url)))
        assertFalse(page.matches(NSURL.URLWithString("https://editor.example/index.html")))
        assertFalse(page.matches(NSURL.URLWithString("https://other.example/index.html?mode=edit")))
        assertFalse(page.matches(null))
    }
}
