package com.revela.core.model

import java.net.IDN
import java.security.MessageDigest

/** Decides from an address alone whether a site is about betting or pornography, or one the owner added. */
class SiteRules(private val list: SiteList?, private val own: Set<String>) {

    fun blocks(address: String): Boolean = hosts(address).any { host ->
        val names = parents(host)
        names.any { it in own } || names.none { it in NEVER } && (saysSo(host) || list != null && names.any(list::contains))
    }

    companion object {

        /** What the owner typed or pasted, as it is kept; null if it is no address. */
        fun ownSite(text: String): String? = Sites.fullHost(text)?.let(::ascii)?.removePrefix("www.")?.takeIf { '.' in it }

        /** The site itself, and the one it shows if it is a translation or a saved copy. */
        private fun hosts(address: String): List<String> {
            val host = Sites.fullHost(address)?.let(::ascii) ?: return emptyList()
            val translated = host.removeSuffix(".translate.goog").takeIf { it != host }
                ?.replace("--", "\u0000")?.replace('-', '.')?.replace('\u0000', '-')
            val path = Sites.clean(address).replaceFirst(START, "").substringAfter('/', "").substringBefore('?')
            val copied = SHOWN_INSIDE.find(path)?.let { Sites.fullHost(it.groupValues[1]) }?.let(::ascii)
            return listOfNotNull(host, translated, copied)
        }

        private val START = Regex("""^https?://""", RegexOption.IGNORE_CASE)

        private val SHOWN_INSIDE = Regex("""(?:https?:/{1,2}|^amp/s/)([^/]+)""")

        /** Browsers show foreign letters as they are; lists hold the plain form. */
        private fun ascii(host: String): String = runCatching { IDN.toASCII(host) }.getOrDefault(host)

        /** a.b.com, then b.com. */
        private fun parents(host: String): List<String> {
            val parts = host.split('.')
            return (0..parts.size - 2).map { parts.drop(it).joinToString(".") }
        }

        /** New addresses of such sites appear every day, but most say what they are. */
        private fun saysSo(host: String): Boolean {
            val labels = host.split('.')
            if (labels.takeLast(2).any { it in PUBLIC }) return false
            val rest = labels.dropLast(1)
            return labels.last() in ENDINGS || ANYWHERE.containsMatchIn(rest.joinToString(".")) ||
                "bet" in rest || rest.any { label -> label.split('-').any { it in WORDS } }
        }

        private val PUBLIC = setOf("gov", "gouv", "gob", "edu", "ac")

        private val ENDINGS = setOf("xxx", "porn", "sex", "adult", "sexy", "bet", "casino", "poker", "bingo")

        /** Not "bet", which is also what French engineering offices call themselves. */
        private val WORDS = setOf("xxx", "sex", "porno", "bets", "betting", "poker", "1win", "bwin")

        /** Pornic and Pornichet are towns. */
        private val ANYWHERE = Regex(
            "porn(?!ic)|xvideo|xnxx|xhamster|hentai|redtube|chaturbate|stripchat|onlyfans|brazzers|sexvideo|sexcam|" +
                "xbet|melbet|linebet|22bet|mostbet|betwinner|megapari|betway|bet365|betclic|unibet|winamax|pokerstars|" +
                "sportsbook|sportsbet|parissportif|paris-sportif|bookmaker|casino|slotonline|slotgacor",
        )

        /** Named like one, but not one: supermarkets, a TV channel, and help for those who want to stop. */
        private val NEVER = setOf(
            "casino.fr", "groupe-casino.fr", "supercasino.fr", "geantcasino.fr", "casinomax.fr", "casinodrive.fr",
            "casinoshopfront.fr", "casino-proximites.fr", "mescoursescasino.fr", "petitcasino.fr", "bet.com",
            "yourbrainonporn.com", "pornhelp.org", "stopaupporno.fr",
        )
    }
}

/**
 * The names of a very long list of sites, each as the first five bytes of its SHA-256, in order.
 * Stored as differences, seven bits at a time; tools/blocklist/build.py writes it.
 */
class SiteList(private val bytes: ByteArray) {

    /** Every [STEP]th entry, and where the one after it starts. */
    private val marks: LongArray
    private val starts: IntArray

    init {
        val marks = ArrayList<Long>()
        val starts = ArrayList<Int>()
        var at = 0
        var key = 0L
        var n = 0
        while (at < bytes.size) {
            var shift = 0
            do {
                val b = bytes[at++].toInt()
                key += (b and 127).toLong() shl shift
                shift += 7
            } while (b < 0)
            if (n++ % STEP == 0) {
                marks += key
                starts += at
            }
        }
        this.marks = marks.toLongArray()
        this.starts = starts.toIntArray()
    }

    operator fun contains(host: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256").digest(host.toByteArray())
        val wanted = (0 until 5).fold(0L) { key, i -> key shl 8 or (digest[i].toLong() and 255) }
        val found = marks.binarySearch(wanted)
        if (found >= 0) return true
        val before = -found - 2
        if (before < 0) return false
        var key = marks[before]
        var at = starts[before]
        while (key < wanted && at < bytes.size) {
            var shift = 0
            do {
                val b = bytes[at++].toInt()
                key += (b and 127).toLong() shl shift
                shift += 7
            } while (b < 0)
        }
        return key == wanted
    }

    private companion object {
        const val STEP = 256
    }
}
