package com.revela.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

class MapEngineTest {

    private val zone: ZoneId = ZoneId.of("Europe/Paris") // has a clock change inside the simulated months
    private val today: LocalDate = LocalDate.parse("2026-12-30")
    private val names = mapOf("com.whatsapp" to "WhatsApp", "video" to "YouTube", "photos" to "Instagram", "mail" to "Gmail", "com.android.chrome" to "Chrome", "anime" to "Anime", "player" to "Player")

    /** What a simulated owner does beyond opening apps at random. */
    private class Habits(
        /** Chance, by date and hour, that an episode begun in WhatsApp continues into a long YouTube stay. */
        val chatToVideo: (LocalDate, Int) -> Double = { _, _ -> 0.0 },
        /** Chance that WhatsApp is glanced at again within minutes of having used it. */
        val recheck: Double = 0.0,
        val mailToChrome: Double = 0.0,
        /** Minutes later to bed after an evening with a long YouTube stay. */
        val videoDelaysBed: Long = 0,
        /** Longest ordinary stay in one app, in seconds; most are far shorter. */
        val longestStay: Double = 1100.0,
        /** Chance that an episode is an evening of anime, which plays in an app of its own. */
        val anime: Double = 0.0,
        /** Chance that the player is opened by itself instead. */
        val playerAlone: Double = 0.0,
    )

    /**
     * Months of app sessions. Evenings differ from mornings and every day has its
     * own favourite apps, so "same time of day" and "one of those days" exist
     * without any app leading to another.
     */
    private fun life(seed: Int, habits: Habits = Habits(), days: Int = 120): List<SessionRow> {
        val random = Random(seed)
        val out = mutableListOf<SessionRow>()
        for (d in days downTo 0) {
            val date = today.minusDays(d.toLong())
            val mood = WEIGHTS.mapValues { exp((random.nextDouble() - 0.5) * 1.2) }
            fun pick(hour: Int): String {
                val w = WEIGHTS.mapValues { (app, w) -> w * mood.getValue(app) * if (app == "video" && hour >= 20) 5 else 1 }
                var x = random.nextDouble() * w.values.sum()
                for ((app, v) in w) { x -= v; if (x < 0) return app }
                return w.keys.last()
            }
            var t = date.atTime(7, random.nextInt(60)).atZone(zone)
            var bed = date.atTime(23, 0).atZone(zone).plusMinutes(random.nextLong(-30, 60))
            var delayed = false
            var last: String? = null
            fun use(app: String, seconds: Long) {
                out += SessionRow(app, t.toInstant().toEpochMilli(), t.plusSeconds(seconds).toInstant().toEpochMilli())
                t = t.plusSeconds(seconds + 1)
            }
            while (t < bed) {
                val again = last == "com.whatsapp" && random.nextDouble() < habits.recheck
                if (again) {
                    use("com.whatsapp", random.nextLong(5, 40))
                    last = if (random.nextDouble() < 0.5) "com.whatsapp" else null
                } else if (habits.anime > 0 && random.nextDouble() < habits.anime) {
                    last = null
                    if (random.nextDouble() >= habits.playerAlone) repeat(2) {
                        use("anime", random.nextLong(20, 90))
                        use("player", random.nextLong(500, 1300))
                    }
                    // Locked in the middle, and taken up again.
                    t = t.plusSeconds(random.nextLong(60, 300))
                    use("player", random.nextLong(300, 900))
                } else {
                    var app = pick(t.hour)
                    val first = app
                    use(app, stay(random, habits))
                    if (first == "com.whatsapp" && random.nextDouble() < habits.chatToVideo(date, t.hour)) {
                        if (t.hour in 20..22 && !delayed) { bed = bed.plusMinutes(habits.videoDelaysBed); delayed = true }
                        use("video", random.nextLong(1500, 3000))
                    } else {
                        repeat(random.nextInt(0, 4)) {
                            app = if (app == "mail" && random.nextDouble() < habits.mailToChrome) "com.android.chrome" else pick(t.hour)
                            use(app, stay(random, habits))
                        }
                    }
                    last = first
                }
                t = t.plusSeconds(if (random.nextDouble() < 0.4) random.nextLong(60, 500) else random.nextLong(600, 4000))
            }
        }
        return out
    }

    /** Mostly short, sometimes very long. */
    private fun stay(random: Random, habits: Habits): Long = (15 * exp(random.nextDouble() * ln(habits.longestStay / 15))).toLong()

    private fun run(
        sessions: List<SessionRow>,
        confirmed: Set<String> = emptySet(),
        rejected: Set<String> = emptySet(),
    ) = MapEngine { names[it] ?: it }.generate(
        MapEngine.Input(
            sessions, Nights.find(sessions, zone), today.toString(), at("2026-12-30T17:30"), zone, confirmed, rejected,
        ),
    )

    private fun at(time: String) = ZonedDateTime.of(java.time.LocalDateTime.parse(time), zone).toInstant().toEpochMilli()
    private fun List<InsightDraft>.of(type: String) = filter { it.type == type }
    private fun InsightDraft.headline() = text.lines().first()

    @Test
    fun `apps used at random are given no links`() {
        val claims = setOf(InsightTypes.CHAIN, InsightTypes.DOOR, InsightTypes.NIGHT_EFFECT, InsightTypes.LOOP_GONE)
        val found = (1..60).flatMap { seed -> run(life(seed, Habits(longestStay = if (seed % 2 == 0) 1100.0 else 2400.0))) }.filter {
            it.type in claims || " leads you to " in it.headline() || "keep going back" in it.headline() ||
                "\"trend\":\"steady\"" !in it.statPayload && it.type == InsightTypes.LOOP
        }
        println("null claims: ${found.size}\n" + found.joinToString("\n") { it.text })
        assertTrue("invented ${found.map { it.text }}", found.size <= 4)
    }

    @Test
    fun `a planted loop is found with its way in, its hold and its hours`() {
        val drafts = run(life(1, Habits(chatToVideo = { _, h -> if (h >= 20) 0.5 else 0.0 })))
        val loop = drafts.of(InsightTypes.LOOP).single { it.dedupeKey == "loop:pull:com.whatsapp:video" }
        assertEquals("WhatsApp leads you to YouTube", loop.headline())
        val stay = Regex("\"staySeconds\":([\\d.]+)").find(loop.statPayload)!!.groupValues[1].toDouble()
        assertTrue("$stay", stay in 1700.0..2800.0)
        val peak = Regex("\"peakHour\":(\\d+)").find(loop.statPayload)!!.groupValues[1].toInt()
        assertTrue("$peak", peak in 19..21)
    }

    @Test
    fun `rechecking and chains are found`() {
        val drafts = run(life(2, Habits(recheck = 0.6, mailToChrome = 0.6)))
        assertTrue(drafts.of(InsightTypes.LOOP).any { it.headline() == "You keep going back to WhatsApp" })
        assertTrue(drafts.of(InsightTypes.CHAIN).any { it.headline() == "After Gmail, you tend to open Chrome" })
    }

    @Test
    fun `an app and the player it opens are one thing`() {
        val drafts = run(life(13, Habits(anime = 0.06)))
        val loop = drafts.of(InsightTypes.LOOP).single { ":anime" in it.dedupeKey }
        assertEquals("You go straight to Anime and stay", loop.headline())
        assertTrue(loop.text, loop.text.endsWith(", Player included."))
        assertTrue(drafts.filter { it !== loop }.joinToString { it.text }, drafts.none { it !== loop && "Player" in it.text })
        assertTrue(drafts.of(InsightTypes.DOOR).isEmpty())
    }

    @Test
    fun `an app that is also opened by itself stays separate, and is still no trap`() {
        val drafts = run(life(13, Habits(anime = 0.12, playerAlone = 0.7)))
        assertTrue(drafts.none { "included" in it.text })
        assertTrue(drafts.of(InsightTypes.DOOR).joinToString { it.text }, drafts.of(InsightTypes.DOOR).isEmpty())
    }

    @Test
    fun `habits that lead from app to app are not joined`() {
        for (seed in 1..10) {
            val sessions = life(seed, Habits(chatToVideo = { _, _ -> 0.5 }, recheck = 0.3, mailToChrome = 0.8))
            val joined = Handovers.find(sessions) { com.revela.core.model.DayKeys.dayKey(it, zone) }.partOf
            assertTrue("$joined", joined.isEmpty())
        }
    }

    @Test
    fun `an app reached in many ways counts with all of its long stays`() {
        val random = Random(4)
        val out = mutableListOf<SessionRow>()
        for (d in 60 downTo 1) {
            var t = today.minusDays(d.toLong()).atTime(9, 0).atZone(zone)
            fun use(app: String, minutes: Double) {
                val end = t.plusSeconds((minutes * 60).toLong())
                out += SessionRow(app, t.toInstant().toEpochMilli(), end.toInstant().toEpochMilli())
                t = end.plusSeconds(1)
            }
            fun rest() { t = t.plusMinutes(random.nextLong(20, 50)) }
            // Two hours a day in the browser, after whichever app came first, and now and then directly.
            for (first in WEIGHTS.keys.filter { it != "com.android.chrome" }.shuffled(random).take(4)) {
                use(first, 0.5); use("com.android.chrome", 25.0 + random.nextInt(8)); rest()
            }
            if (d % 4 == 0) { use("com.android.chrome", 22.0); rest() }
            // Five apps with less, but always opened directly.
            for (app in listOf("one", "two", "three", "four", "five").shuffled(random).take(3)) { use(app, 22.0); rest() }
            repeat(4) { use(WEIGHTS.keys.random(random), 1.0); rest() }
        }
        val loops = run(out).of(InsightTypes.LOOP)
        assertEquals("Chrome holds you, whatever you opened first", loops.first().headline())
        assertTrue("the others still fit in", loops.size > 2)
    }

    @Test
    fun `evenings that end later are linked to the app and shown in its loop`() {
        val drafts = run(life(3, Habits(chatToVideo = { _, h -> if (h in 20..22) 0.35 else 0.0 }, videoDelaysBed = 70)))
        val effect = drafts.of(InsightTypes.NIGHT_EFFECT).single { "YouTube" in it.text }
        assertTrue(effect.text, Regex("Evenings with YouTube end .* later").containsMatchIn(effect.text))
        val loop = drafts.of(InsightTypes.LOOP).first { it.dedupeKey.endsWith(":video") }
        assertFalse(loop.statPayload, "\"nightLater\":null" in loop.statPayload)
    }

    @Test
    fun `a loop that stopped is reported as faded and no longer as current`() {
        val drafts = run(life(4, Habits(chatToVideo = { d, _ -> if (d < today.minusDays(62)) 0.3 else 0.0 })))
        assertTrue(drafts.of(InsightTypes.LOOP).none { it.dedupeKey == "loop:pull:com.whatsapp:video" })
        assertEquals(listOf("A loop that faded: WhatsApp to YouTube"), drafts.of(InsightTypes.LOOP_GONE).map { it.headline() })
    }

    @Test
    fun `a loop that grew says so`() {
        val drafts = run(life(5, Habits(chatToVideo = { d, _ -> if (d < today.minusDays(28)) 0.08 else 0.35 })))
        val loop = drafts.of(InsightTypes.LOOP).single { it.dedupeKey == "loop:pull:com.whatsapp:video" }
        assertTrue(loop.statPayload, Regex("\"trend\":\"(growing|new)\"").containsMatchIn(loop.statPayload))
    }

    @Test
    fun `verdicts steer the map`() {
        val sessions = life(6, Habits(chatToVideo = { _, h -> if (h >= 18) 0.4 else 0.0 }, recheck = 0.5))
        val before = run(sessions).of(InsightTypes.LOOP)
        val wrong = before.first().dedupeKey
        val right = before.last().dedupeKey
        val after = run(sessions, confirmed = setOf(right), rejected = setOf(wrong)).of(InsightTypes.LOOP)
        assertTrue(after.none { it.dedupeKey == wrong })
        assertEquals(right, after.maxBy { it.confidence }.dedupeKey)
    }

    @Test
    fun `cards are readable, unique and few`() {
        for (seed in 1..10) {
            val drafts = run(life(seed, Habits(chatToVideo = { _, _ -> 0.2 }, recheck = 0.4, mailToChrome = 0.5)))
            assertEquals(drafts.size, drafts.map { it.dedupeKey }.distinct().size)
            assertTrue(drafts.of(InsightTypes.LOOP).size in 1..5)
            assertTrue(drafts.all { it.type in InsightTypes.MAP })
            drafts.forEach { d ->
                assertEquals(d.text, 2, d.text.lines().size)
                assertFalse(d.text, Regex("-\\d|NaN|null|com\\.").containsMatchIn(d.text))
            }
        }
    }

    @Test
    fun `silent before two weeks and without sessions`() {
        assertTrue(run(life(1, days = 13)).isEmpty())
        assertTrue(run(emptyList()).isEmpty())
    }

    @Test
    fun `coming back within half a minute continues the episode`() {
        fun session(app: String, from: Int, to: Int) = SessionRow(app, from * 1000L, to * 1000L)
        val episodes = Episodes.build(
            listOf(session("a", 100, 110), session("a", 111, 120), session("b", 145, 150), session("a", 181, 190)), zone,
        )
        assertEquals(listOf(listOf("a", "b"), listOf("a")), episodes.map { e -> e.visits.map { it.appPkg } })
        assertEquals(listOf(24, 9), episodes.map { it.seconds })
    }

    private companion object {
        val WEIGHTS = mapOf(
            "com.whatsapp" to 30.0, "video" to 6.0, "photos" to 14.0, "mail" to 12.0, "com.android.chrome" to 14.0, "maps" to 4.0,
        )
    }
}
