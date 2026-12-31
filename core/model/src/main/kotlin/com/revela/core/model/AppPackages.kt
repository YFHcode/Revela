package com.revela.core.model

/** What can be said about an app from its package name alone. */
object AppPackages {

    /** Parts of Android you pass through rather than use. The home screen is added at runtime. */
    val SYSTEM_UI = setOf(
        "android",
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.miui.securitycenter",
        "com.miui.home",
        "com.mi.android.globallauncher",
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        // Come with the phone and work for Facebook and Messenger in the background.
        "com.facebook.appmanager",
        "com.facebook.services",
        "com.facebook.system",
    )

    /** Alarm clocks open themselves, so they say nothing about when or how a day starts. */
    fun isAlarmClock(pkg: String): Boolean = "deskclock" in pkg || "clockpackage" in pkg

    /** Apps whose notifications come from people. Everything else (shops, news) has no "contact". */
    fun isMessaging(pkg: String): Boolean = pkg in MESSAGING

    private val MESSAGING = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "com.facebook.orca", "com.facebook.mlite",
        "org.telegram.messenger", "org.thoughtcrime.securesms", "com.instagram.android",
        "com.snapchat.android", "com.discord", "com.viber.voip", "com.tencent.mm", "jp.naver.line.android",
        "com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging",
        "com.microsoft.teams", "com.Slack", "com.imo.android.imoim",
    )

    /** Apps opened to find something out: browsers, search, maps, assistants. */
    fun isLookup(pkg: String): Boolean = pkg in LOOKUP || Sites.isSite(pkg) && Sites.brand(pkg) in LOOKUP_SITES

    private val LOOKUP_SITES = setOf("google", "bing", "duckduckgo", "ecosia", "qwant", "wikipedia", "maps", "translate", "gemini", "chatgpt", "claude", "perplexity")

    private val LOOKUP = setOf(
        "com.android.chrome", "org.mozilla.firefox", "com.brave.browser", "com.opera.browser",
        "com.opera.mini.native", "com.microsoft.emmx", "com.sec.android.app.sbrowser", "com.mi.globalbrowser",
        "com.android.browser", "com.duckduckgo.mobile.android", "com.google.android.googlequicksearchbox",
        "com.google.android.apps.maps", "com.waze", "com.google.android.apps.translate",
        "com.openai.chatgpt", "com.anthropic.claude", "com.google.android.apps.bard", "org.wikipedia",
    )

    /** Browsers built on Chrome's code, whose address bar Revela can read. The accessibility service names the same ones. */
    val READABLE_BROWSERS = setOf("com.android.chrome", "com.chrome.beta", "org.chromium.chrome", "com.brave.browser", "com.microsoft.emmx")

    /** Apps nobody should be asked to leave closed for a day: people, work, money, getting around. */
    fun isEssential(pkg: String): Boolean = pkg !in SOCIAL && (isMessaging(pkg) || isLookup(pkg) || pkg in GOING ||
        NEEDED.any { it in pkg.lowercase() })

    /** They carry messages, but are mostly opened to scroll. */
    private val SOCIAL = setOf("com.instagram.android", "com.snapchat.android", "com.discord")

    private val NEEDED = listOf(
        "dialer", "incallui", "contacts", "camera", "settings", "mail", ".gm", "outlook", "bank", "wallet", "authenticator",
        "calendar", "health",
    )

    /** What opening this app usually leads to in the world outside, as "to ...", or null. */
    fun decision(pkg: String): String? = when {
        pkg in FOOD || isSiteOf(pkg, FOOD_SITES) -> "order food"
        pkg in SHOPPING || isSiteOf(pkg, SHOPPING_SITES) -> "shop"
        pkg in GOING || isSiteOf(pkg, GOING_SITES) -> "go somewhere"
        else -> null
    }

    private fun isSiteOf(key: String, brands: Set<String>) = Sites.isSite(key) && Sites.brand(key) in brands

    private val FOOD_SITES = setOf("ubereats", "deliveroo", "glovoapp", "just-eat", "doordash", "grubhub", "wolt", "foodpanda", "talabat")

    private val SHOPPING_SITES = setOf(
        "amazon", "temu", "shein", "aliexpress", "ebay", "zalando", "vinted", "leboncoin", "jumia", "avito", "etsy",
        "zara", "hm", "asos", "sephora", "fnac", "cdiscount", "decathlon", "backmarket", "marjanemall",
    )

    private val GOING_SITES = setOf("booking", "airbnb", "uber", "skyscanner", "blablacar", "oncf", "sncf-connect")

    private val FOOD = setOf(
        "com.ubercab.eats", "com.deliveroo.orderapp", "com.glovo", "com.justeat.app.fr", "com.justeat.app.uk",
        "com.takeaway.android", "com.dd.doordash", "com.grubhub.android", "com.app.tgtg", "com.wolt.android",
        "com.foodpanda.android", "com.talabat", "com.jumia.food", "com.mcdo.mcdonalds",
    )

    private val SHOPPING = setOf(
        "com.amazon.mShop.android.shopping", "com.zzkko", "com.einnovation.temu", "com.alibaba.aliexpresshd",
        "com.ebay.mobile", "de.zalando.mobile", "fr.vinted", "fr.leboncoin", "com.jumia.android", "ma.avito.orion",
        "com.contextlogic.wish", "com.etsy.android", "com.hm.goe", "com.inditex.zara", "com.decathlon.app",
        "com.cdiscount.android", "com.fnac.android", "com.backmarket", "com.asos.app", "com.sephora",
    )

    private val GOING = setOf(
        "com.google.android.apps.maps", "com.waze", "com.ubercab", "ee.mtakso.client", "sinet.startup.inDriver",
        "com.comuto", "com.vsct.vsc.mobile.horaireetresa.android", "com.citymapper.app.release",
        "com.booking", "com.airbnb.android", "com.heetch", "com.careem.acma",
    )

    private val KNOWN = mapOf(
        "com.whatsapp" to "WhatsApp",
        "com.netflix.mediaclient" to "Netflix",
        "com.facebook.orca" to "Messenger",
        "com.facebook.katana" to "Facebook",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.twitter.android" to "X",
        "com.google.android.gm" to "Gmail",
        "com.google.android.apps.messaging" to "Messages",
        "com.google.android.youtube" to "YouTube",
        "com.google.android.googlequicksearchbox" to "Google",
        "org.thoughtcrime.securesms" to "Signal",
    )

    private val GENERIC = setOf(
        "com", "org", "net", "io", "co", "app", "apps", "android", "mobile", "client", "main", "google", "free", "lite",
    )

    /**
     * Readable name for a site, or for an app Android can no longer describe (uninstalled):
     * the most specific part of the package, so "com.instagram.android" reads
     * "Instagram" and not "android".
     */
    fun fallbackName(pkg: String): String {
        Sites.name(pkg)?.let { return it }
        KNOWN[pkg]?.let { return it }
        val parts = pkg.split('.')
        val part = parts.lastOrNull { it.lowercase() !in GENERIC } ?: parts.last()
        return part.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
