package com.jdcr.hybrid.android.engine

import com.jdcr.hybrid.engine.NavigationListener
import org.junit.Assert.assertEquals
import org.junit.Test

class MainFrameNavigationTest {
    private val navigation = MainFrameNavigation()
    private val events = mutableListOf<String>()
    private val listener = object : NavigationListener {
        override fun onPageStarted(url: String) { events.add("start $url") }
        override fun onPageFinished(url: String) { events.add("finish $url") }
        override fun onPageFailed(url: String, error: Throwable) { events.add("fail $url") }
    }

    @Test fun redirectRejectsOldTerminalEventsAndStopDiscardsPendingNavigation() {
        navigation.begin(listener)
        navigation.start("a")
        navigation.start("b")
        navigation.finish("a")
        navigation.fail("a", Exception())
        navigation.finish("b")
        navigation.begin(listener)
        navigation.start("c")
        navigation.clear()
        navigation.finish("c")
        navigation.fail("c", Exception())
        assertEquals(listOf("start a", "start b", "finish b", "start c"), events)
    }

    @Test fun sameUrlReloadIsVisibleButOnlyOneCompletionIsDelivered() {
        navigation.begin(listener)
        navigation.start("a")
        navigation.finish("a")
        navigation.start("a")
        navigation.finish("a")
        navigation.fail("a", Exception())
        navigation.clear()
        navigation.start("b")
        assertEquals(listOf("start a", "finish a", "start a"), events)
    }

    @Test fun reentrantLoadDuringFailureSurvivesAndIgnoresLateCallbacks() {
        navigation.begin(object : NavigationListener by listener {
            override fun onPageFailed(url: String, error: Throwable) {
                navigation.begin(listener)
                navigation.start("new")
            }
        })
        navigation.fail("old", Exception())
        navigation.fail("old", Exception())
        navigation.finish("old")
        navigation.finish("new")
        assertEquals(listOf("start new", "finish new"), events)
    }
}
