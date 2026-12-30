package com.revela.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

class WhyEngineTest {

    private val zone: ZoneId = ZoneId.of("Europe/Paris")
    private val today: LocalDate = LocalDate.parse("2026-12-30")
    private val names = mapOf(CHAT to "WhatsApp", "video" to "YouTube", "photos" to "Instagram", FOOD to "Uber Eats", "shop" to "Shop", "news" to "News")

    /** What is planted in a simulated life; all zero means every signal is unrelated to the phone. */
    private class Life(
        /** Chance to pick up the phone for a message, by sender. */
        val answers: Map<Long, Double> = emptyMap(),
        val homeLong: Boolean = false,
        val videoOnArrival: Double = 0.0,
        /** Extra minutes of phone per hour of meetings, and per thousand steps. */
        val perBusyHour: Double = 0.0,
        val perThousandSteps: Double = 0.0,
        val photosBeforeFood: Double = 0.0,
        val boredIsLong: Boolean = false,
        val tiredAfterShortNights: Boolean = false,
        val videoFeels: Map<CheckInAnswer, Int> = mapOf(CheckInAnswer.SAME to 1, CheckInAnswer.BETTER to 1, CheckInAnswer.WORSE to 1),
        val days: Int = 80,
    )

    private fun simulate(seed: Int, life: Life = Life()): WhyEngine.Input {
        val random = Random(seed)
        val sessions = mutableListOf<SessionRow>()
        val notices = mutableListOf<Notice>()
        val checkIns = mutableListOf<CheckIn>()
        val stays = mutableListOf<Stay>()
        val busy = HashMap<String, Double>()
        val steps = HashMap<String, Double>()

        for (d in life.days downTo 1) {
            val date = today.minusDays(d.toLong())
            val key = date.toString()
            // Without the odd weekday at home, place and kind of day could not be told apart.
            val workday = date.dayOfWeek.value <= 5 && random.nextDouble() < 0.8
            busy[key] = if (random.nextDouble() < 0.3) 0.0 else random.nextDouble(30.0, 400.0)
            steps[key] = random.nextDouble(1500.0, 14000.0)
            val stretch = 1 + (life.perBusyHour * busy.getValue(key) / 60 + life.perThousandSteps * steps.getValue(key) / 1000) / 60
            fun at(hour: Int, minute: Int) = date.atTime(hour, minute).atZone(zone)
            val leave = at(8, random.nextInt(20, 50))
            val back = at(17, random.nextInt(60)).plusMinutes(random.nextLong(0, 90))
            if (workday) {
                stays += Stay(HOME, at(4, 0).ms(), leave.ms())
                stays += Stay(WORK, leave.plusMinutes(35).ms(), back.minusMinutes(35).ms())
                stays += Stay(HOME, back.ms(), at(4, 0).plusDays(1).ms())
            } else {
                stays += Stay(HOME, at(4, 0).ms(), at(4, 0).plusDays(1).ms())
            }
            fun atHome(t: ZonedDateTime) = stays.any { it.placeId == HOME && t.ms() in it.startTs..it.endTs }

            var t = at(7, random.nextInt(60))
            val bed = at(23, 0).plusMinutes(random.nextLong(-40, 70))
            var arrived = !workday
            var nextMessage = t.plusSeconds(random.nextLong(600, 5000))
            while (t < bed) {
                val start = t
                val picks = mutableListOf<Pair<String, Long>>()
                var bored = false
                if (!arrived && t > back) {
                    arrived = true
                    if (random.nextDouble() < life.videoOnArrival) picks += "video" to random.nextLong(600, 2000)
                }
                if (picks.isEmpty()) {
                    bored = random.nextDouble() < 0.3
                    val long = random.nextDouble() < (if (life.homeLong) (if (atHome(t)) 0.3 else 0.04) else if (life.boredIsLong) (if (bored) 0.7 else 0.05) else 0.12)
                    repeat(random.nextInt(1, 4)) {
                        val app = APPS.random(random)
                        picks += app to (if (long) random.nextLong(700, 1500) else random.nextLong(5, 150))
                        if (app == "photos" && random.nextDouble() < life.photosBeforeFood) picks += FOOD to random.nextLong(60, 400)
                    }
                    if (random.nextDouble() < 0.06) picks += FOOD to random.nextLong(60, 400)
                }
                for ((app, seconds) in picks) {
                    val end = t.plusSeconds((seconds * stretch).toLong())
                    sessions += SessionRow(app, t.ms(), end.ms())
                    t = end.plusSeconds(1)
                }
                if (random.nextDouble() < 0.12) {
                    val answer = if (bored) CheckInAnswer.BORED else listOf(CheckInAnswer.REPLY, CheckInAnswer.NEED, CheckInAnswer.UNSURE).random(random)
                    checkIns += CheckIn(CheckInKind.WHY, start.ms(), picks.first().first, answer)
                }
                if (picks.any { it.first == "video" && it.second > 600 } && random.nextDouble() < 0.2) {
                    checkIns += CheckIn(CheckInKind.MOOD, start.ms(), "video", life.videoFeels.flatMap { (a, n) -> List(n) { a } }.random(random))
                }
                // Conversations: the next message is far likelier just after the phone was used, and so is the next pickup.
                val hot = random.nextDouble() < 0.5
                var resume = t.plusSeconds(if (hot) random.nextLong(40, 600) else random.nextLong(900, 5400))
                nextMessage = if (random.nextDouble() < 0.5) t.plusSeconds(random.nextLong(20, 600)) else t.plusSeconds(random.nextLong(600, 6000))
                while (nextMessage < resume) {
                    val sender = random.nextLong(1, 5)
                    val pulled = random.nextDouble() < (life.answers[sender] ?: 0.0)
                    notices += Notice(nextMessage.ms(), CHAT, sender, if (random.nextDouble() < 0.7) pulled else null)
                    if (pulled) resume = nextMessage.plusSeconds(random.nextLong(5, 90))
                    nextMessage = nextMessage.plusSeconds(random.nextLong(300, 5000))
                }
                if (random.nextDouble() < 0.1) notices += Notice(t.plusSeconds(random.nextLong(10, 4000)).ms(), "shop", null, false)
                t = resume
            }
        }
        val nights = Nights.find(sessions, zone)
        for (night in nights) {
            val low = if (life.tiredAfterShortNights) night.restMinutes < 460 else random.nextDouble() < 0.4
            if (random.nextDouble() < 0.6) {
                val first = night.morning.atTime(8, 0).atZone(zone).ms()
                checkIns += CheckIn(CheckInKind.ENERGY, first, CHAT, if (low) CheckInAnswer.LOW else CheckInAnswer.OKAY)
            }
        }
        return WhyEngine.Input(
            episodes = Episodes.build(sessions, zone).filter { it.dayKey < today.toString() },
            todayKey = today.toString(), now = today.atTime(17, 0).atZone(zone).ms(), zone = zone, nights = nights,
            notices = notices, contacts = mapOf(1L to "Samira", 2L to "Karim", 3L to "Lina", 4L to "Omar"),
            checkIns = checkIns, stays = stays, places = mapOf(HOME to "Home", WORK to "Work"), busyMinutes = busy, steps = steps,
        )
    }

    private fun ZonedDateTime.ms() = toInstant().toEpochMilli()
    private fun engine(input: WhyEngine.Input) = WhyEngine({ names[it] ?: it }, input)
    private fun run(input: WhyEngine.Input) = engine(input).generate()
    private fun List<InsightDraft>.of(type: String) = filter { it.type == type }
    private fun InsightDraft.headline() = text.lines().first()
    private fun InsightDraft.percents() = Regex("(\\d+)%").findAll(text).map { it.groupValues[1].toInt() }.toList()

    @Test
    fun `unrelated signals are given no meaning`() {
        val claims = setOf(
            InsightTypes.MESSAGE_TRIGGER, InsightTypes.PERSON_TRIGGER, InsightTypes.PERSON_OPENED, InsightTypes.MOOD, InsightTypes.PLACE_EFFECT,
            InsightTypes.ARRIVAL, InsightTypes.DAY_LOAD, InsightTypes.MOVEMENT, InsightTypes.DECISION,
        )
        val all = (1..60).map { run(simulate(it)) }
        val found = all.flatten().filter {
            it.type in claims || it.type == InsightTypes.ENERGY && "follow shorter" in it.text || it.type == InsightTypes.REASONS && "Bored, you" in it.text
        }
        val led = all.mapNotNull { it.of(InsightTypes.LEADING).singleOrNull() }.map { d -> Regex("your phone (\\d+)%").find(d.text)!!.groupValues[1].toInt() }
        println("null claims: ${found.size}\n" + found.joinToString("\n") { it.text } + "\nphone's share when it has none: $led")
        assertTrue("invented ${found.map { it.text }}", found.size <= 5)
        assertTrue("$led", led.size == 60 && led.average() < 3)
    }

    @Test
    fun `messages that bring the owner back are found, with who sends them and who leads`() {
        val input = simulate(1, Life(answers = mapOf(1L to 0.75, 2L to 0.2, 3L to 0.2, 4L to 0.2)))
        val drafts = run(input)
        println(drafts.joinToString("\n") { it.text })
        assertEquals("WhatsApp messages bring you to the phone", drafts.of(InsightTypes.MESSAGE_TRIGGER).single().headline())
        val person = drafts.of(InsightTypes.PERSON_TRIGGER).single()
        assertEquals("Samira pulls you in more than others do", person.headline())
        assertEquals("You go to Samira first", drafts.of(InsightTypes.PERSON_OPENED).single().headline())
        assertEquals("deleting the contact must delete this", ",1,", person.entityIds)
        val lead = drafts.of(InsightTypes.LEADING).single().percents()
        assertTrue("$lead", lead[1] in 8..40)
        val pulled = input.episodes.filter { e -> input.notices.any { e.startTs - it.ts in 0..120_000 } }
        assertEquals("message", engine(input).triggerOf(pulled)!!["kind"])
    }

    @Test
    fun `ignored notifications are named`() {
        assertEquals("You ignore Shop's notifications", run(simulate(2, Life(answers = mapOf(1L to 0.5)))).of(InsightTypes.IGNORED).single().headline())
    }

    @Test
    fun `reasons, mood and energy come from the answers`() {
        val drafts = run(simulate(3, Life(boredIsLong = true, tiredAfterShortNights = true, videoFeels = mapOf(CheckInAnswer.WORSE to 8, CheckInAnswer.SAME to 1))))
        assertTrue(drafts.of(InsightTypes.REASONS).single().text, "Bored, you stay" in drafts.of(InsightTypes.REASONS).single().text)
        assertEquals("Long stays in YouTube leave you worse", drafts.of(InsightTypes.MOOD).single().headline())
        assertEquals("Your low-energy mornings follow shorter nights", drafts.of(InsightTypes.ENERGY).single().headline())
    }

    @Test
    fun `places and arriving are found`() {
        val home = run(simulate(4, Life(homeLong = true))).of(InsightTypes.PLACE_EFFECT)
        assertTrue("${home.map { it.text }}", home.any { it.headline() == "Home: you get pulled in more easily there" })
        println(home.joinToString("\n") { it.text })
        val arrival = run(simulate(5, Life(videoOnArrival = 0.8))).of(InsightTypes.ARRIVAL).single()
        assertEquals("Arriving at Home sets off YouTube", arrival.headline())
    }

    @Test
    fun `full days and walking are found in the right direction`() {
        assertEquals("Full days come with more phone", run(simulate(6, Life(perBusyHour = 12.0))).of(InsightTypes.DAY_LOAD).single().headline())
        val walking = run(simulate(7, Life(perThousandSteps = -4.0))).of(InsightTypes.MOVEMENT).single()
        assertEquals("Days with more walking come with less phone", walking.headline())
    }

    @Test
    fun `what comes before ordering is found`() {
        val decision = run(simulate(8, Life(photosBeforeFood = 0.3))).of(InsightTypes.DECISION).single()
        assertEquals("Instagram often comes right before Uber Eats", decision.headline())
        assertTrue(decision.text, "to order food" in decision.text)
    }

    @Test
    fun `texts are readable and keys unique`() {
        for (seed in 1..10) {
            val drafts = run(simulate(seed, Life(answers = mapOf(1L to 0.7), homeLong = true, photosBeforeFood = 0.3, perBusyHour = 10.0)))
            assertEquals(drafts.size, drafts.map { it.dedupeKey }.distinct().size)
            drafts.forEach { d ->
                assertTrue(d.type in InsightTypes.MAP)
                assertEquals(d.text, 2, d.text.lines().size)
                assertFalse(d.text, Regex("-\\d|NaN|null|com\\.").containsMatchIn(d.text))
            }
        }
    }

    @Test
    fun `without any signal there is nothing to say`() {
        val bare = simulate(9).let { WhyEngine.Input(it.episodes, it.todayKey, it.now, zone) }
        assertEquals(emptyList<String>(), run(bare).map { it.text })
        assertNull(engine(bare).triggerOf(bare.episodes))
        assertTrue(WhyEngine({ it }, WhyEngine.Input(emptyList(), today.toString(), 0, zone)).generate().isEmpty())
    }

    @Test
    fun `questions stay few, spread out and about something just done`() {
        val random = Random(1)
        repeat(50) { round ->
            val day = today.minusDays(round.toLong())
            val asked = mutableListOf<CheckInQuestion>()
            val episodes = mutableListOf<Episode>()
            var t = day.atTime(6, 40).atZone(zone)
            while (t < day.atTime(23, 50).atZone(zone)) {
                if (random.nextDouble() < 0.7) {
                    val start = t.minusMinutes(random.nextLong(3, 14)).ms()
                    val seconds = random.nextInt(5, if (random.nextDouble() < 0.1) 2400 else 120).coerceAtMost(150)
                    episodes += Episode(day.toString(), t.hour, start, start + seconds * 1000L, listOf(Visit(CHAT, start, seconds)))
                }
                CheckInPlanner.next(t.ms(), zone, episodes, asked, random.nextDouble())?.let { asked += it }
                t = t.plusMinutes(15)
            }
            assertTrue(asked.count { it.kind == CheckInKind.WHY } <= CheckInPlanner.MAX_WHY)
            assertTrue(asked.count { it.kind == CheckInKind.ENERGY } <= 1 && asked.count { it.kind == CheckInKind.MOOD } <= 1)
            asked.zipWithNext { a, b -> assertTrue(b.askedTs - a.askedTs >= 90 * 60_000L) }
            asked.forEach { q -> assertTrue(q.askedTs - q.aboutTs <= 60 * 60_000L) }
        }
        val start = today.atTime(15, 0).atZone(zone).ms()
        val long = Episode(today.toString(), 15, start, start + 1_800_000, listOf(Visit(CHAT, start, 60), Visit("video", start + 60_000, 1740)))
        val mood = CheckInPlanner.next(start + 1_860_000, zone, listOf(long), emptyList(), 0.9)
        assertNotNull(mood)
        assertEquals(CheckInKind.MOOD to "video", mood!!.kind to mood.app)
        assertNull("too late to remember", CheckInPlanner.next(start + 5_400_000, zone, listOf(long), emptyList(), 0.0))
    }

    private companion object {
        const val CHAT = "com.whatsapp"
        const val FOOD = "com.ubercab.eats"
        const val HOME = 11L
        const val WORK = 12L
        val APPS = listOf(CHAT, "video", "photos", "news", "news")
    }
}
