package me.lovearound.android

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The hour between signals to anyone: how long until this account's next
 * one. The server says it on the socket (`limits`) and in its answers to a
 * send, and these come in any order. Counted by the clock that runs since
 * the phone started, sleep included, so setting the time changes nothing
 * while the process lives; saved by the clock on the wall for the next one.
 */
class AnyoneWait(
    private val prefs: SharedPreferences,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val wall: () -> Long = System::currentTimeMillis,
) {
    /** When the next one can go, by `clock`; null: now, as far as is known. */
    var until by mutableStateOf(saved()); private set

    /** When the server last answered a send: a socket opened before that may still bring older news. */
    private var answeredAt: Long? = null

    /** Whole minutes until the next signal to anyone, or null if it can go now. */
    fun minutes(now: Long = clock()): Int? {
        val left = (until ?: return null) - now
        return if (left > 0) ((left + 59_999) / 60_000).toInt() else null
    }

    /**
     * The socket's `limits`: replaces what was known. Only a socket opened
     * before the last answer to a send can't shorten the wait: what it says
     * may have been true before that send.
     */
    fun told(seconds: Int, openedAt: Long) {
        val next = clock() + seconds * 1000L
        val older = answeredAt?.let { openedAt <= it } ?: false
        if (!older || next > (until ?: 0)) set(next)
    }

    /**
     * 202 to a send begun at `startedAt`: the hour began somewhere between
     * then and now. If `limits` has already said when, that stays.
     */
    fun accepted(startedAt: Long) {
        answeredAt = clock()
        if ((until ?: 0) < startedAt + HOUR) set(clock() + HOUR)
    }

    /**
     * 429: one went from elsewhere this hour. Never shortens a wait that
     * `limits` brought while the answer was on its way. Without a time in it,
     * a whole hour, unless something better is known.
     */
    fun refused(retryAfter: Int?) {
        if (retryAfter == null) {
            if (minutes() == null) set(clock() + HOUR)
            return
        }
        answeredAt = clock()
        val next = clock() + retryAfter.coerceIn(0, 3600) * 1000L
        if (next > (until ?: 0)) set(next)
    }

    /** Signed out: the next account has its own hour. */
    fun clear() {
        answeredAt = null
        set(null)
    }

    private fun set(at: Long?) {
        val left = (at ?: 0) - clock()
        until = at?.takeIf { left > 0 }
        // Kept as when the last one went, as every version has.
        prefs.edit().putLong(SAVED, if (until == null) 0 else wall() + left - HOUR).apply()
    }

    private fun saved(): Long? {
        val sentAt = prefs.getLong(SAVED, 0)
        // Over an hour: the clock was set back since.
        val left = (sentAt + HOUR - wall()).coerceAtMost(HOUR)
        return if (sentAt > 0 && left > 0) clock() + left else null
    }

    companion object {
        private const val HOUR = 3_600_000L
        private const val SAVED = "anyoneSentAt"

        private var shared: Pair<Context, AnyoneWait>? = null

        /** The process's one, for the app, its widgets and quick settings. */
        @Synchronized fun of(context: Context): AnyoneWait {
            val app = context.applicationContext
            shared?.let { (owner, wait) -> if (owner === app) return wait }
            return AnyoneWait(app.getSharedPreferences("app", Context.MODE_PRIVATE)).also { shared = app to it }
        }
    }
}
