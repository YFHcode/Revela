package com.revela.capture

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import com.revela.core.model.SiteList
import com.revela.core.model.SiteRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Whether betting and porn sites are blocked, and the code that decides it. Only a
 * salted hash of the code is kept, so nobody can look it up or bring it back.
 */
class SiteBlock(private val prefs: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {

    data class State(val on: Boolean, val hasCode: Boolean, val own: Set<String>)

    sealed interface Answer {
        data object Right : Answer
        data object Wrong : Answer

        /** Too many wrong codes; no code counts until then. */
        data class Wait(val until: Long) : Answer
    }

    private val mutex = Mutex()
    private val _state = MutableStateFlow(read())
    val state: StateFlow<State> = _state

    private fun read() = State(prefs.getBoolean(ON, false), prefs.contains(HASH), prefs.getStringSet(OWN, null).orEmpty().toSet())

    private fun change(edit: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(edit).commit()
        _state.value = read()
    }

    /** Chooses the first code, or another one while nothing is blocked. */
    suspend fun createCode(code: String) = mutex.withLock {
        check(!state.value.on) { "The code is needed to change this" }
        save(code)
    }

    suspend fun changeCode(old: String, new: String): Answer = ifRight(old) { save(new) }

    suspend fun turnOn(code: String): Answer = ifRight(code) { change { putBoolean(ON, true) } }

    suspend fun turnOff(code: String): Answer = ifRight(code) { change { putBoolean(ON, false) } }

    suspend fun removeSite(host: String, code: String): Answer = ifRight(code) { change { putStringSet(OWN, state.value.own - host) } }

    /** Blocking more needs no code. */
    fun addSite(host: String) = change { putStringSet(OWN, state.value.own + host) }

    fun wipe() {
        check(!state.value.on) { "The code is needed to change this" }
        change { clear() }
    }

    private suspend fun ifRight(code: String, action: suspend () -> Unit): Answer = mutex.withLock {
        val until = prefs.getLong(LOCKED_UNTIL, 0)
        if (now() < until) return Answer.Wait(until)
        val salt = prefs.getString(SALT, null)?.unhex()
        val hash = prefs.getString(HASH, null)?.unhex()
        if (salt == null || hash == null) return Answer.Wrong
        if (MessageDigest.isEqual(hash, hash(code, salt))) {
            change { remove(FAILS).remove(LOCKED_UNTIL) }
            action()
            return Answer.Right
        }
        val fails = prefs.getInt(FAILS, 0) + 1
        val wait = waitAfter(fails)
        change { putInt(FAILS, fails).putLong(LOCKED_UNTIL, now() + wait) }
        return if (wait > 0) Answer.Wait(now() + wait) else Answer.Wrong
    }

    private suspend fun save(code: String) {
        require(isCode(code))
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val hash = hash(code, salt)
        change { putString(SALT, salt.hex()).putString(HASH, hash.hex()).remove(FAILS).remove(LOCKED_UNTIL) }
    }

    /** Slows down trying them all. More rounds would keep the owner waiting on slow phones for little: a code is only digits. */
    private suspend fun hash(code: String, salt: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256)).encoded
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun String.unhex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    companion object {
        private const val ON = "on"
        private const val SALT = "salt"
        private const val HASH = "hash"
        private const val FAILS = "fails"
        private const val LOCKED_UNTIL = "locked_until"
        private const val OWN = "own_sites"
        private const val ROUNDS = 20_000
        private const val FREE_TRIES = 5

        fun isCode(code: String): Boolean = code.length in 4..12 && code.all { it in '0'..'9' }

        /** Nothing for the first few, then half a minute, doubling up to an hour. */
        internal fun waitAfter(fails: Int): Long =
            if (fails < FREE_TRIES) 0 else (30_000L shl (fails - FREE_TRIES).coerceAtMost(7)).coerceAtMost(60 * 60_000L)

        @Volatile
        private var instance: SiteBlock? = null

        fun of(context: Context): SiteBlock = instance ?: synchronized(this) {
            instance ?: SiteBlock(context.applicationContext.getSharedPreferences("revela_block", Context.MODE_PRIVATE)).also { instance = it }
        }

        fun rules(context: Context, own: Set<String>): SiteRules = SiteRules(list(context), own)

        private var list: SiteList? = null

        @Synchronized
        private fun list(context: Context): SiteList =
            list ?: SiteList(context.assets.open("blocked.bin").use { it.readBytes() }).also { list = it }

        /** Browsers whose address bar has been tried out with Revela. */
        val CHECKED_BROWSERS = setOf("com.android.chrome", "com.chrome.beta", "org.chromium.chrome")

        /** Every other app that opens any web address: Revela can't check them, so they are closed while blocking is on. */
        fun otherBrowsers(context: Context): Set<String> {
            val anyPage = Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
            return context.packageManager.queryIntentActivities(anyPage, PackageManager.MATCH_ALL)
                .mapTo(mutableSetOf()) { it.activityInfo.packageName } - CHECKED_BROWSERS - context.packageName
        }
    }
}

/** What to do about a page that must go. Leaving it once is usually enough; some pages send you straight back. */
class WayOut {

    enum class Step { BACK, OTHER_PAGE, HOME }

    private var tries = 0
    private var last = 0L

    fun next(now: Long): Step {
        tries = if (now - last > FORGET_MS) 1 else tries + 1
        last = now
        return when (tries) {
            1, 2 -> Step.BACK
            3 -> Step.OTHER_PAGE
            else -> Step.HOME
        }
    }

    private companion object {
        const val FORGET_MS = 6_000L
    }
}
