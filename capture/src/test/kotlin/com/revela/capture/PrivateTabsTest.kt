package com.revela.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateTabsTest {

    private var allowed = true
    private var showing: Boolean? = false
    private var unsure = false
    private val tabs = PrivateTabs({ allowed }, { showing }, { unsure }, { _, it -> unsure = it })

    private fun mayBeOpen() = tabs.mayBeOpen("chrome")

    @Test
    fun `the notification comes and goes with private tabs`() {
        assertFalse(mayBeOpen())
        showing = true
        assertTrue(mayBeOpen())
        showing = false
        tabs.onGone("chrome", bySwiping = false)
        assertFalse(mayBeOpen())
        assertTrue(tabs.canTell("chrome"))
    }

    @Test
    fun `swiping it away does not make private tabs ordinary`() {
        showing = true
        mayBeOpen()
        showing = false
        tabs.onGone("chrome", bySwiping = true)
        assertTrue(mayBeOpen())
        assertFalse(tabs.canTell("chrome"))
        // The next private tab brings a new one, which its browser takes away in the end.
        showing = true
        assertTrue(mayBeOpen())
        showing = false
        tabs.onGone("chrome", bySwiping = false)
        assertFalse(mayBeOpen())
    }

    @Test
    fun `without permission to notify nothing is certain, nor right after it was given`() {
        allowed = false
        assertTrue(mayBeOpen())
        allowed = true
        assertTrue(mayBeOpen())
        tabs.onGone("chrome", bySwiping = false)
        assertFalse(mayBeOpen())
    }

    @Test
    fun `without notification access every tab may be private`() {
        showing = null
        assertTrue(mayBeOpen())
        assertFalse(tabs.canTell("chrome"))
        showing = false // connected again: nothing was missed
        assertFalse(mayBeOpen())
    }
}
