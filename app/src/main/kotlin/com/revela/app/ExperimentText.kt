package com.revela.app

import com.revela.analysis.DayBook
import com.revela.analysis.TestAction
import com.revela.analysis.TestDesign
import com.revela.analysis.TestOutcome
import com.revela.analysis.TestResult
import com.revela.analysis.TestVerdict
import com.revela.app.ui.formatDuration
import com.revela.core.model.AppPackages
import com.revela.core.model.Sites
import com.revela.insights.ExperimentProgress
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Everything an experiment says to the owner. "Causes" is used here and nowhere
 * else in the app: only a randomised test can show it.
 */
class ExperimentText(private val label: (String) -> String) {

    private fun inside(app: String) = Sites.inside(app, label(app))

    fun question(d: TestDesign): String {
        val app = label(d.app)
        return when (d.action) {
            TestAction.MUTE -> "Do $app notifications make you pick up the phone?"
            TestAction.EVENING -> "Does $app in the evening keep you on the phone later?"
            TestAction.CLOSED -> when (d.outcome) {
                TestOutcome.APP_TIME -> "Does $app lead you into ${label(d.target!!)}?"
                TestOutcome.PICKUPS -> "Without $app, would you pick up the phone less?"
                else -> "Without $app, would you spend less time on the phone?"
            }
            TestAction.SHORT -> "If you kept $app short, would you spend less time on the phone?"
        }
    }

    /** What to do on a test day. */
    fun todo(d: TestDesign): String = when (d.action) {
        TestAction.MUTE -> "Turn off ${label(d.app)}'s notifications"
        TestAction.EVENING -> "No ${label(d.app)} after ${clock(d.fromMinute!!)}"
        TestAction.CLOSED -> "Leave ${label(d.app)} closed"
        TestAction.SHORT -> "Keep ${label(d.app)} under ${DayBook.SHORT_S / 60} minutes each time"
    }

    fun usual(d: TestDesign): String = when (d.action) {
        TestAction.MUTE -> "${label(d.app)}'s notifications on, as usual"
        else -> "${label(d.app)} as you like"
    }

    fun measured(d: TestDesign): String = when (d.outcome) {
        TestOutcome.PICKUPS -> "how often you pick up the phone"
        TestOutcome.PHONE_TIME -> "your total time on the phone"
        TestOutcome.APP_TIME -> "your time ${inside(d.target!!)}"
        TestOutcome.PHONE_DOWN -> "when you put the phone down for the night"
    }

    /** What to keep in mind before starting; null when there is nothing. */
    fun caution(d: TestDesign): String? = when (d.action) {
        TestAction.MUTE -> "You won't be alerted to new messages on test days, so look when it suits you. Android may let you " +
            "turn off messages only and keep calls: choose that if you need the calls."
        TestAction.SHORT -> "Open it as often as you need. Its time adds up until you put the phone down." +
            if (AppPackages.isMessaging(d.app)) " Take the calls you need, even if a long one means the plan wasn't kept that day." else ""
        TestAction.EVENING, TestAction.CLOSED -> null
    }

    fun planTitle(p: ExperimentProgress): String {
        val d = p.experiment.design
        return when (p.isTestDay) {
            null -> if (p.today < p.round.start) "Starts tomorrow" else "All days done"
            true -> todo(d) + if (d.action == TestAction.EVENING) " tonight" else " today"
            false -> "Usual day: ${usual(d)}"
        }
    }

    fun planDetail(p: ExperimentProgress): String {
        val d = p.experiment.design
        val app = label(d.app)
        return when (p.isTestDay) {
            null -> if (p.today < p.round.start) "Today, use the phone as you always do. Each morning Revela tells you what kind of day it is." else "The answer comes tomorrow, once last night can be counted."
            true -> when (d.action) {
                TestAction.MUTE -> if (p.soFar == 0) "Nothing from $app has come through so far." else "${count(p.soFar, "notification")} came through so far today."
                TestAction.EVENING -> if (p.soFar == 0) "You haven't opened it since then." else "${formatDuration(p.soFar.toDouble())} ${inside(d.app)} since ${clock(d.fromMinute!!)}."
                TestAction.CLOSED -> if (p.soFar == 0) "Kept so far." else "${formatDuration(p.soFar.toDouble())} ${inside(d.app)} so far today."
                TestAction.SHORT -> if (p.soFar == 0) "You haven't opened it so far." else "Longest stay so far today: ${formatDuration(p.soFar.toDouble())}."
            }
            false -> if (d.action == TestAction.MUTE) {
                if (p.soFar == 0) "If they're still off, turn them back on." else "They're coming through."
            } else "Nothing to do. These days are what the test days are compared with."
        }
    }

    // --- Answers -----------------------------------------------------------------

    fun verdict(v: TestVerdict?): String = when (v) {
        TestVerdict.CAUSE -> "Cause"
        TestVerdict.NO_EFFECT -> "No effect"
        else -> "Not sure yet"
    }

    fun headline(d: TestDesign, r: TestResult?): String {
        val app = label(d.app)
        if (r == null) return "Too few days could be compared"
        val size = amount(d.outcome, r.effect)
        val less = r.effect < 0
        return when (r.verdict) {
            TestVerdict.CAUSE -> when (d.action) {
                TestAction.MUTE -> if (less) "$app notifications cause about $size a day" else "Muting $app makes you pick up the phone more: about $size a day"
                TestAction.EVENING -> if (less) "$app in the evening keeps you on the phone $size later" else "Without $app in the evening, you stay on the phone $size later"
                TestAction.CLOSED -> when (d.outcome) {
                    TestOutcome.APP_TIME -> if (less) "$app causes about $size a day ${inside(d.target!!)}" else "Without $app, you spend $size more a day ${inside(d.target!!)}"
                    TestOutcome.PICKUPS -> if (less) "$app causes about $size a day" else "Without $app, you pick up the phone more: about $size a day"
                    else -> if (less) "$app adds about $size a day to your phone time" else "Without $app, you spend $size more a day on the phone"
                }
                TestAction.SHORT -> if (less) "Long stays ${inside(d.app)} add about $size a day to your phone time" else "With $app kept short, you spend $size more a day on the phone"
            }
            TestVerdict.NO_EFFECT -> when (d.action) {
                TestAction.MUTE -> "$app notifications don't change how often you pick up the phone"
                TestAction.EVENING -> "$app in the evening doesn't change when you put the phone down"
                TestAction.CLOSED -> when (d.outcome) {
                    TestOutcome.APP_TIME -> "$app isn't what leads you into ${label(d.target!!)}"
                    TestOutcome.PICKUPS -> "Without $app, you pick up the phone just as often"
                    else -> "Without $app, the time goes to other apps"
                }
                TestAction.SHORT -> "With $app kept short, the time goes to other apps"
            }
            TestVerdict.UNSURE -> "The answer isn't clear yet"
        }
    }

    fun detail(d: TestDesign, r: TestResult?): String = when {
        r == null -> "The phone was off, paused or barely used on too many of them."
        r.verdict == TestVerdict.CAUSE && d.action == TestAction.CLOSED && d.outcome == TestOutcome.PHONE_TIME && r.effect < 0 && -r.effect < r.appSeconds * 0.85 ->
            "On usual days you spend ${formatDuration(r.appSeconds)} in it. Without it, part of that went to other apps."
        r.verdict == TestVerdict.NO_EFFECT -> (if (d.action == TestAction.MUTE) "They may decide when you look, but without them you look about as often. " else "") + "If there is a difference, it's probably smaller than ${amount(d.outcome, maxOf(abs(r.low), abs(r.high)))}" +
            if (d.outcome == TestOutcome.PHONE_DOWN) "." else " a day."
        r.verdict == TestVerdict.UNSURE && r.testDays > 0 && r.followedDays < r.testDays * 0.7 ->
            "You kept to the plan on ${r.followedDays} of ${count(r.testDays, "test day")}. That's too few to tell."
        r.verdict == TestVerdict.UNSURE -> "The real difference is somewhere ${range(d.outcome, r)}. More days would narrow that down."
        else -> "That's the difference between your test days and your usual days, and chance can't easily explain it."
    }

    /** What the owner could do with it, for the manual; null when it helps nothing. */
    fun help(d: TestDesign, r: TestResult): String? {
        if (r.verdict != TestVerdict.CAUSE || r.effect >= 0) return null
        val size = amount(d.outcome, r.effect)
        val gain = when (d.outcome) {
            TestOutcome.PICKUPS -> "about $size fewer a day"
            TestOutcome.PHONE_DOWN -> "the phone goes down $size earlier"
            TestOutcome.APP_TIME -> "about $size less ${inside(d.target!!)} a day"
            TestOutcome.PHONE_TIME -> "about $size less on the phone a day"
        }
        return "${todo(d)}: $gain"
    }

    fun range(outcome: TestOutcome, r: TestResult): String {
        fun way(v: Double) = when (outcome) {
            TestOutcome.PHONE_DOWN -> if (v < 0) "earlier" else "later"
            TestOutcome.PICKUPS -> if (v < 0) "fewer" else "more"
            else -> if (v < 0) "less" else "more"
        }
        if (r.low < 0 != r.high < 0) return "between ${amount(outcome, r.low)} ${way(r.low)} and ${amount(outcome, r.high)} ${way(r.high)}"
        val (near, far) = listOf(r.low, r.high).sortedBy { abs(it) }
        return "between ${amount(outcome, near)} and ${amount(outcome, far)} ${way(near)}"
    }

    fun value(outcome: TestOutcome, v: Double): String = when (outcome) {
        TestOutcome.PICKUPS -> "${v.roundToInt()}"
        TestOutcome.PHONE_DOWN -> clock((v + 12 * 60).roundToInt())
        else -> formatDuration(v)
    }

    fun name(outcome: TestOutcome, target: String? = null): String = when (outcome) {
        TestOutcome.PICKUPS -> "Pickups a day"
        TestOutcome.PHONE_TIME -> "Time on the phone a day"
        TestOutcome.APP_TIME -> "Time ${inside(target!!)} a day"
        TestOutcome.PHONE_DOWN -> "Phone goes down at"
    }

    private fun amount(outcome: TestOutcome, v: Double): String = when (outcome) {
        TestOutcome.PICKUPS -> count(abs(v).roundToInt(), "pickup")
        TestOutcome.PHONE_DOWN -> formatDuration(abs(v) * 60)
        else -> formatDuration(abs(v))
    }

    private fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"

    companion object {
        fun clock(minutes: Int): String = Math.floorMod(minutes, 24 * 60).let { "%02d:%02d".format(java.util.Locale.US, it / 60, it % 60) }
    }
}
