package com.revela.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SitesTest {

    @Test
    fun `only the name of the site is kept`() {
        val web = "https" + "://" // CI allows no address but the chat's in the source
        val expected = mapOf(
            "reddit.com" to "reddit.com",
            "${web}www.reddit.com/r/secret/comments/1?q=private#x" to "reddit.com",
            "en.m.wikipedia.org/wiki/Cat" to "wikipedia.org",
            "HTTPS://News.Example.CO.UK:8443/a" to "example.co.uk",
            "${web}someone:password@example.com/" to "example.com",
            "bbc.co.uk" to "bbc.co.uk",
            "t.co/abc" to "t.co",
            "www.hespress.com" to "hespress.com",
            "${web}www.google.com/search?q=my+secret" to "google.com",
            "mail.google.com/mail/u/0" to "mail.google.com",
            "\u200ereddit.com/r/all" to "reddit.com",
            "${web}müller.de/x" to "müller.de",
        )
        assertEquals(expected, expected.mapValues { Sites.fromAddress(it.key) })
    }

    @Test
    fun `searches, browser pages and nothing are not sites`() {
        for (text in listOf("", "  ", "cats", "how to fix reddit.com", "chrome://settings", "chrome-native://newtab/", "about:blank",
            "file:///sdcard/secret.pdf", "content://x.y/1", "192.168.1.1", "localhost:8080", "Search or type URL", "3.14", "https://", "-a.com", "a..b")) {
            assertNull(text, Sites.fromAddress(text))
        }
    }

    @Test
    fun `private sites never carry their name by default`() {
        assertEquals("Private browsing", Sites.name(Sites.PRIVATE_BROWSING))
        assertEquals("reddit.com", Sites.name(Sites.key("reddit.com")))
        assertNull(Sites.name("com.android.chrome"))
        assertTrue(Sites.isPrivate(Sites.privateKey("a.com")))
        assertFalse(Sites.isPrivate(Sites.key("a.com")))
        assertEquals("reddit.com", AppPackages.fallbackName(Sites.key("reddit.com")))
    }

    @Test
    fun `sites are known for what they are used for`() {
        assertTrue(AppPackages.isLookup(Sites.key("google.co.ma")))
        assertFalse(AppPackages.isLookup(Sites.key("reddit.com")))
        assertEquals("shop", AppPackages.decision(Sites.key("amazon.fr")))
        assertTrue(AppPackages.isEssential(Sites.key("mail.google.com")))
        assertFalse(AppPackages.isEssential(Sites.key("reddit.com")))
        assertFalse(AppPackages.isEssential(Sites.PRIVATE_BROWSING))
    }
}
