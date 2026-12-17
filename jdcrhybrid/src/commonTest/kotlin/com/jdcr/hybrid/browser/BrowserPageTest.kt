package com.jdcr.hybrid.browser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class BrowserPageTest {
    @Test
    fun navigationAndReloadKeepTheOriginalView() {
        val view = Any()
        val events = mutableListOf<String>()
        val page = BrowserPage<Any, String>(
            view,
            navigate = { target, url ->
                assertSame(view, target)
                events.add(url)
            },
            refresh = {
                assertSame(view, it)
                events.add("refresh")
            },
            release = { events.add("closed") },
        )
        page.load("https://first.example/")
        page.load("https://second.example/")
        page.reload()
        assertSame(view, page.view)
        page.destroy()
        assertEquals(listOf("https://first.example/", "https://second.example/", "refresh", "closed"), events)
    }

    @Test
    fun destructionInvalidatesViewBeforeReentrantCallbacks() {
        var releases = 0
        lateinit var page: BrowserPage<Any, String>
        page = BrowserPage(
            Any(),
            navigate = { _, _ -> error("late load") },
            refresh = { error("late reload") },
            release = {
                releases++
                assertFailsWith<IllegalStateException> { page.view }
                page.load("https://late.example/")
                page.destroy()
            },
        )
        page.destroy()
        page.reload()
        page.destroy()
        assertEquals(1, releases)
    }
}
