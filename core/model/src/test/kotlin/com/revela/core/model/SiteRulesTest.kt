package com.revela.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** With the list that ships in the app. */
class SiteRulesTest {

    private val web = "https" + "://"
    private val list = SiteList(File("../../capture/src/main/assets/blocked.bin").readBytes())
    private val rules = SiteRules(list, own = setOf("reddit.com"))

    private fun names(file: String) = File("../../tools/blocklist/$file").readLines().flatMap { it.substringBefore('#').split(' ') }.filter { it.isNotBlank() }

    @Test
    fun `betting and pornography are blocked wherever they are`() {
        listOf(
            "pornhub.com", "fr.pornhub.com/view_video.php?viewkey=1", "${web}www.xvideos.com/", "m.xnxx.com", "xhamster.desi", "youporn.com",
            "chaturbate.com", "onlyfans.com", "beeg.com", "spankbang.com", "www.bet365.com/#/HO/", "winamax.fr/paris-sportifs", "betclic.fr", "unibet.fr",
            "pmu.fr", "parionssport.fdj.fr", "1xbet.com", "ma.1xbet.com/fr", "stake.com", "bwin.fr", "pokerstars.fr", "sisal.ma", "croxyproxy.com",
            "brand-new-porn-site.io", "1xbet-maroc-77.xyz", "melbet-46296.top", "lucky.casino", "anything.xxx", "sports.bet.br",
        ).forEach { assertTrue(it, rules.blocks(it)) }
    }

    @Test
    fun `everything else stays open`() {
        listOf(
            "google.com/search?q=porn", "youtube.com", "wikipedia.org", "fr.wikipedia.org/wiki/Casino", "x.com", "tumblr.com", "someone.blogspot.com",
            "facebook.com", "instagram.com", "hespress.com", "lequipe.fr", "lemonde.fr", "avito.ma", "alphabet.com", "betterhelp.com", "sussex.ac.uk",
            "essex.gov.uk", "middlesex.edu", "diabetes.org", "tibet.net", "elisabeth.fr", "analytics.google.com", "ville-pornic.fr", "pornichet.fr",
            "cams.scotiabank.com", "judiciary.uk", "poderjudicial.es", "bet-ingenierie.fr", "amazon.fr/dp/B0/?ref=pornhub.com", "192.168.0.1",
            "chrome://settings", "porn videos", "", "github.com", "vercel.app", "my-shop.netlify.app", "web.archive.org",
        ).forEach { assertFalse(it, rules.blocks(it)) }
        names("allow.txt").forEach { assertFalse(it, rules.blocks("www.$it/page")) }
    }

    @Test
    fun `what the build added is in the list`() = names("extra.txt").forEach { assertTrue(it, rules.blocks(it)) }

    @Test
    fun `translations and saved copies do not get around it`() {
        listOf(
            "www-pornhub-com.translate.goog/?_x_tr_sl=en", "my--brand--sex-xvideos-com.translate.goog",
            "web.archive.org/web/2020/${web}beeg.com/", "web.archive.org/web/2020/http:/beeg.com", "google.com/amp/s/www.beeg.com/a",
        ).forEach { assertTrue(it, rules.blocks(it)) }
        assertFalse(rules.blocks("www-lemonde-fr.translate.goog/sport"))
        assertFalse(rules.blocks("web.archive.org/web/2020/${web}lemonde.fr/"))
    }

    @Test
    fun `the owner's own sites count with everything under them`() {
        assertTrue(rules.blocks("old.reddit.com/r/all"))
        assertFalse(SiteRules(list, emptySet()).blocks("old.reddit.com"))
        assertTrue("before the list is read", SiteRules(null, emptySet()).blocks("pornhub.com"))
        assertEquals("reddit.com", SiteRules.ownSite(" ${web}www.Reddit.com/r/all "))
        assertEquals("xn--bcher-kva.de", SiteRules.ownSite("bücher.de"))
        assertEquals(null, SiteRules.ownSite("not a site"))
        assertEquals(null, SiteRules.ownSite("reddit"))
    }
}
