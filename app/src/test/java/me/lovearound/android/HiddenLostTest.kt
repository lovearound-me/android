package me.lovearound.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** «Нет связи с …» put away by hand: what stays away, and what comes back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HiddenLostTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("app", Context.MODE_PRIVATE)
    private fun process() = HiddenLost(prefs)
    private val hidden = process()

    private fun lamp(id: String, seen: String?) = Device(id, "lamp", id, listOf("receive"), seen, online = false)
    private val lamp = lamp("lamp", "2026-12-01T10:00:00.000Z")
    private val kitty = lamp("kitty", "2026-12-02T10:00:00.000Z")
    private fun HiddenLost.shows(vararg lost: Device) = shown(lost.toList()).map { it.id }

    @Test fun nothingIsHiddenByItself() {
        assertEquals(listOf("lamp", "kitty"), hidden.shows(lamp, kitty))
    }

    @Test fun hiddenIsNotShown() {
        hidden.hide(listOf(lamp))
        assertEquals(emptyList<String>(), hidden.shows(lamp))
    }

    @Test fun itStaysHiddenInTheNextProcess() {
        hidden.hide(listOf(lamp))
        assertEquals(listOf("kitty"), process().shows(lamp, kitty))
    }

    @Test fun backInTouchAndLostAgainItIsShown() {
        hidden.hide(listOf(lamp))
        val again = lamp.copy(lastSeenAt = "2026-12-05T10:00:00.000Z")
        assertEquals(listOf("lamp"), hidden.shows(again))
        assertEquals(listOf("lamp"), process().shows(again))
        hidden.hide(listOf(again))
        assertEquals(emptyList<String>(), process().shows(again))
    }

    /** The server writes milliseconds, its database gives the time back without them. */
    @Test fun theSameMomentWrittenAnotherWayIsTheSame() {
        hidden.hide(listOf(lamp))
        assertEquals(emptyList<String>(), hidden.shows(lamp.copy(lastSeenAt = "2026-12-01T10:00:00Z")))
    }

    @Test fun anotherLostLaterIsShownAlone() {
        hidden.hide(listOf(lamp))
        assertEquals(listOf("kitty"), hidden.shows(lamp, kitty))
        hidden.hide(listOf(kitty))
        assertEquals(emptyList<String>(), hidden.shows(lamp, kitty))
    }

    @Test fun severalAreHiddenTogether() {
        hidden.hide(listOf(lamp, kitty))
        assertEquals(emptyList<String>(), process().shows(lamp, kitty))
    }

    @Test fun signingOutForgetsAll() {
        hidden.hide(listOf(lamp, kitty))
        hidden.clear()
        assertEquals(listOf("lamp", "kitty"), hidden.shows(lamp, kitty))
        assertEquals(listOf("lamp", "kitty"), process().shows(lamp, kitty))
    }

    @Test fun aDeviceGoneFromTheListIsForgottenAndTheOthersAreKept() {
        hidden.hide(listOf(lamp, kitty))
        hidden.loaded(listOf(kitty))
        assertEquals(listOf("lamp"), process().shows(lamp, kitty))
        assertEquals(1, prefs.getStringSet("hiddenLost", null)?.size)
    }

    @Test fun whatCannotBeReadIsNothingHidden() {
        prefs.edit().putStringSet("hiddenLost", setOf("lamp", "lamp x", "")).commit()
        assertEquals(listOf("lamp"), process().shows(lamp))
    }
}
