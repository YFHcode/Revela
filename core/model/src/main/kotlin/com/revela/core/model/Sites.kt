package com.revela.core.model

/**
 * Websites take the place of the browser in the analysis, so they need keys that
 * can stand where a package name does. No package name contains a colon.
 */
object Sites {

    private const val OPEN = "site:"
    private const val PRIVATE = "private:"

    /** Everything seen in private tabs, without saying what. */
    const val PRIVATE_BROWSING = PRIVATE

    fun key(host: String): String = OPEN + host

    /** Names a private site; only for the page on which the owner asked to see them. */
    fun privateKey(host: String): String = PRIVATE + host

    fun isPrivate(key: String): Boolean = key.startsWith(PRIVATE)

    fun isSite(key: String): Boolean = key.startsWith(OPEN) || isPrivate(key)

    /** Null when [key] is an app. */
    fun name(key: String): String? = when {
        key == PRIVATE_BROWSING -> "Private browsing"
        isSite(key) -> host(key)
        else -> null
    }

    /** People are in an app but on a site. */
    fun inside(key: String, name: String): String = if (isSite(key) && key != PRIVATE_BROWSING) "on $name" else "in $name"

    fun host(key: String): String = key.substringAfter(':')

    /** The first part of the address, which is what a brand keeps from country to country. */
    fun brand(key: String): String = host(key).substringBefore('.')

    /** Parts of Google that are used for different things. */
    private val GOOGLE = setOf(
        "mail", "docs", "drive", "maps", "translate", "photos", "calendar", "meet", "news", "gemini", "classroom", "keep", "play", "scholar",
    )

    /** What stands before a two-letter country in addresses such as example.co.uk. */
    private val SECOND_LEVEL = setOf("co", "com", "org", "net", "gov", "gouv", "gob", "ac", "edu", "go", "or", "ne", "press")

    private val HOST = Regex("""[\p{L}\p{N}]([\p{L}\p{N}-]*[\p{L}\p{N}])?(\.[\p{L}\p{N}]([\p{L}\p{N}-]*[\p{L}\p{N}])?)+""")

    private const val SECURE = "https"

    /** Only at the start: an address can carry another one further on. */
    private val SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")

    /**
     * The site in an address bar, or null if it shows a search, a page of the browser
     * itself or nothing. The rest of the address is dropped here and goes nowhere.
     */
    fun fromAddress(text: String): String? {
        val parts = fullHost(text)?.split('.') ?: return null
        val size = if (parts.size > 2 && parts.last().length == 2 && parts[parts.size - 2] in SECOND_LEVEL) 3 else 2
        val site = parts.takeLast(size)
        val part = parts.dropLast(size).lastOrNull()
        return (if (site.first() == "google" && part in GOOGLE) listOf(part!!) + site else site).joinToString(".")
    }

    /** Like [fromAddress], with everything that stands before the name of the site. */
    internal fun fullHost(text: String): String? {
        val address = clean(text)
        if (address.any(Char::isWhitespace)) return null
        val scheme = SCHEME.find(address)?.value.orEmpty()
        if (scheme.lowercase() !in setOf("", "http://", "$SECURE://")) return null
        val host = address.drop(scheme.length).takeWhile { it !in "/?#" }.substringAfterLast('@').substringBefore(':')
            .lowercase().removeSuffix(".")
        if (!HOST.matches(host)) return null
        val top = host.substringAfterLast('.')
        return host.takeIf { top.length >= 2 && top.any(Char::isLetter) } // not 192.168.0.1
    }

    /** Without the invisible marks browsers put around an address. */
    internal fun clean(text: String): String = text.filterNot { Character.getType(it) == Character.FORMAT.toInt() }.trim()
}
