package me.lovearound.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The hour of signals to anyone: what the server's words do to it, in whatever order they come. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnyoneWaitTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("app", Context.MODE_PRIVATE)
    /** Since the phone started, and on the wall: only the second one jumps. */
    private var now = 1_000_000L
    private var wall = 1_790_000_000_000L
    private fun process() = AnyoneWait(prefs, { now }, { wall })
    private val wait = process()

    private fun pass(seconds: Int) { now += seconds * 1000L; wall += seconds * 1000L }

    @Test fun theServersSecondsReplaceWhatWasKnown() {
        wait.told(3540, openedAt = now)
        assertEquals(59, wait.minutes())
        wait.told(61, openedAt = now)
        assertEquals(2, wait.minutes())
        wait.told(0, openedAt = now)
        assertNull(wait.minutes())
    }

    @Test fun itCountsDownToNothing() {
        wait.told(120, openedAt = now)
        pass(60)
        assertEquals(1, wait.minutes())
        pass(60)
        assertNull(wait.minutes())
    }

    @Test fun aClockSetForwardOrBackChangesNothingWhileTheProcessLives() {
        wait.told(1800, openedAt = now)
        wall += 5 * 3600_000L
        assertEquals(30, wait.minutes())
        wall -= 30 * 3600_000L
        assertEquals(30, wait.minutes())
    }

    @Test fun aNewProcessGoesOnFromTheSavedTime() {
        wait.told(1800, openedAt = now)
        pass(600)
        // The phone was restarted: its own clock starts from nothing.
        now = 5_000
        assertEquals(20, process().minutes())
        wait.told(0, openedAt = now)
        assertNull(process().minutes())
    }

    @Test fun aSavedTimeFromTheFutureIsAnHourAtMost() {
        wait.told(1800, openedAt = now)
        wall -= 30 * 3600_000L
        assertEquals(60, process().minutes())
    }

    @Test fun theTimeAnOlderVersionSavedCounts() {
        prefs.edit().putLong("anyoneSentAt", wall - 50 * 60_000L).commit()
        assertEquals(10, process().minutes())
    }

    @Test fun acceptedIsAWholeHour() {
        wait.accepted(startedAt = now)
        assertEquals(now + 3600_000L, wait.until)
    }

    /** The answer may take its time; the hour began when the server said so. */
    @Test fun anAnswerAfterTheLimitsDoesNotBeginTheHourAgain() {
        val started = now
        pass(1)
        wait.told(3600, openedAt = started - 5_000)
        val until = wait.until
        pass(30)
        wait.accepted(started)
        assertEquals(until, wait.until)
    }

    @Test fun anOldZeroDuringTheSendGivesWayToTheAnswer() {
        val started = now
        wait.told(0, openedAt = started - 100)
        wait.accepted(started)
        assertEquals(60, wait.minutes())
    }

    /** A socket opened before the answer may still bring what was true before it. */
    @Test fun anOldZeroAfterTheAnswerIsNotTaken() {
        val opened = now
        pass(1)
        wait.accepted(startedAt = now)
        pass(1)
        wait.told(0, openedAt = opened)
        assertEquals(60, wait.minutes())
    }

    @Test fun aSocketOpenedAfterTheAnswerIsBelieved() {
        wait.accepted(startedAt = now)
        pass(60)
        wait.told(0, openedAt = now)
        assertNull(wait.minutes())
    }

    @Test fun refusedWaitsExactlyWhatTheServerSays() {
        wait.refused(25 * 60)
        assertEquals(25, wait.minutes())
        val opened = now - 1000
        wait.told(0, opened)
        assertEquals(25, wait.minutes())
    }

    @Test fun refusedWithinTheHourOnly() {
        wait.refused(9000)
        assertEquals(60, wait.minutes())
        wait.clear()
        wait.refused(-5)
        assertNull(wait.minutes())
    }

    /** No time in the refusal: an hour, unless the server has said more exactly, before or after. */
    @Test fun refusedWithoutATime() {
        wait.refused(null)
        assertEquals(60, wait.minutes())
        wait.told(1200, openedAt = now - 1000)
        assertEquals(20, wait.minutes())
        wait.refused(null)
        assertEquals(20, wait.minutes())
    }

    /** Another device's signal took the next hour while the refusal was on its way. */
    @Test fun aLateRefusalDoesNotShortenANewerHour() {
        wait.told(3600, openedAt = now - 5_000)
        wait.refused(1)
        assertEquals(60, wait.minutes())
    }

    /** Signed out: nothing of the last account's is left, not even for a socket opened before. */
    @Test fun clearForgetsTheAnswerToo() {
        wait.accepted(startedAt = now)
        wait.clear()
        assertNull(wait.minutes())
        assertNull(process().minutes())
        wait.told(600, openedAt = now - 1000)
        assertEquals(10, wait.minutes())
    }
}
