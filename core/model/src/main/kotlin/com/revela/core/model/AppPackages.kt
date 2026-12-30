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
    fun isLookup(pkg: String): Boolean = pkg in LOOKUP

    private val LOOKUP = setOf(
        "com.android.chrome", "org.mozilla.firefox", "com.brave.browser", "com.opera.browser",
        "com.opera.mini.native", "com.microsoft.emmx", "com.sec.android.app.sbrowser", "com.mi.globalbrowser",
        "com.android.browser", "com.duckduckgo.mobile.android", "com.google.android.googlequicksearchbox",
        "com.google.android.apps.maps", "com.waze", "com.google.android.apps.translate",
        "com.openai.chatgpt", "com.anthropic.claude", "com.google.android.apps.bard", "org.wikipedia",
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
     * Readable name for an app Android can no longer describe (uninstalled):
     * the most specific part of the package, so "com.instagram.android" reads
     * "Instagram" and not "android".
     */
    fun fallbackName(pkg: String): String {
        KNOWN[pkg]?.let { return it }
        val parts = pkg.split('.')
        val part = parts.lastOrNull { it.lowercase() !in GENERIC } ?: parts.last()
        return part.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
