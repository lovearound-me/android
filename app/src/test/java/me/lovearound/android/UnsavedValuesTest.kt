package me.lovearound.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A setting being saved is not undone by an answer that doesn't have it yet; and what the search shows. */
class UnsavedValuesTest {
    private val unsaved = UnsavedValues()
    private fun lamp(brightness: Int?, rev: String = "r1", name: String = "Лампа") =
        Device("d1", name = name, rev = rev, values = mapOf("ring" to buildMap<String, JsonElement> {
            put("color", JsonPrimitive("#E86A9A"))
            brightness?.let { put("brightness", JsonPrimitive(it)) }
        }))
    /** Not the server's values yet: no `rev`, so they go to no toy. */
    private fun unconfirmed(brightness: Int?) = lamp(brightness).copy(rev = null)
    private fun set(value: Int) = unsaved.change("d1", "ring", "brightness", JsonPrimitive(value))
    private fun got(answer: Device) = unsaved.settled(answer)
    private fun save(value: Int) { set(value); unsaved.take("d1"); unsaved.saved("d1") }

    @Test fun aListKeepsWhatWaitsAndWhatIsOnItsWay() {
        assertEquals(lamp(50), got(lamp(50)))
        set(20)
        assertEquals(unconfirmed(20), got(lamp(50)))
        unsaved.take("d1")
        assertEquals(unconfirmed(20), got(lamp(50)))
        set(30)
        assertEquals(unconfirmed(30), got(lamp(50)))
        // Another device, and other settings of this one, are the server's.
        assertEquals(lamp(50).copy(id = "d2"), got(lamp(50).copy(id = "d2")))
        assertEquals("Ночник", got(lamp(50, name = "Ночник")).name)
    }

    /** «Настройки применены» is about what the page shows, not about what was before it. */
    @Test fun nothingUnsavedCountsAsApplied() {
        val answer = lamp(50).copy(applied = "r1")
        assertTrue(got(answer).isApplied)
        set(20)
        assertFalse(got(answer).isApplied)
        unsaved.take("d1")
        assertFalse(got(answer).isApplied)
        unsaved.saved("d1")
        assertTrue(got(lamp(20, "r2").copy(applied = "r2")).isApplied)
    }

    @Test fun nullOnItsWayStaysTheDefault() {
        unsaved.change("d1", "ring", "brightness", JsonNull)
        unsaved.take("d1")
        assertEquals(unconfirmed(null), got(lamp(50)))
    }

    /** Read before the save, come after it: asked for again. */
    @Test fun aListOlderThanASaveIsReadAgain() = runBlocking {
        val answers = mutableListOf(lamp(50, "r1"), lamp(20, "r2"))
        val list = unsaved.upToDate { answers.removeAt(0).also { if (answers.size == 1) save(20) } }
        assertEquals(lamp(20, "r2"), list)
        // With no save in the middle, once is enough.
        assertEquals(lamp(70, "r3"), unsaved.upToDate { lamp(70, "r3") })
    }

    /** One save taken, the next refused, and only then the list read before both. */
    @Test fun anOldListDoesNotBringBackARefusedValue() = runBlocking {
        var asked = 0
        val list = unsaved.upToDate {
            asked += 1
            if (asked == 1) {
                save(20)
                set(90); unsaved.take("d1"); unsaved.refused("d1")
                lamp(50, "r1")
            } else lamp(20, "r2")
        }
        assertEquals(lamp(20, "r2"), got(list!!))
        assertEquals(2, asked)
    }

    @Test fun aListIsNotReadForever() = runBlocking {
        var asked = 0
        assertNull(unsaved.upToDate { asked += 1; save(asked); lamp(50) })
        assertEquals(3, asked)
    }

    @Test fun anAnswerFromBeforeASignOutIsNobodys() = runBlocking {
        val before = unsaved.mark()
        assertNull(unsaved.upToDate { unsaved.clear(); lamp(50) })
        assertTrue(unsaved.isOver(before))
        assertFalse(unsaved.isOver(unsaved.mark()))
    }

    @Test fun aRemovedDeviceTakesItsChangesAlongAndOldListsAreStale() {
        val before = unsaved.mark()
        set(20)
        unsaved.take("d1")
        set(30)
        unsaved.forget("d1")
        assertFalse(unsaved.has("d1"))
        assertTrue(unsaved.isStale("d1", before))
        assertFalse(unsaved.isStale("d2", before))
    }

    @Test fun aRefusedValueIsForgotten() {
        set(20)
        unsaved.take("d1")
        unsaved.refused("d1")
        assertEquals(lamp(50), got(lamp(50)))
        assertFalse(unsaved.has("d1"))
    }

    @Test fun aRefusalIsCountedOnceAndASaveIsNone() {
        save(20)
        unsaved.refused("d1")
        assertEquals(0, unsaved.refusals("d1"))
        set(30)
        unsaved.take("d1")
        unsaved.refused("d1")
        unsaved.refused("d1")
        assertEquals(1, unsaved.refusals("d1"))
    }

    @Test fun anAnswerAskedForBeforeTheCardWasEditedIsStale() {
        val before = unsaved.mark()
        unsaved.edited("d1")
        assertTrue(unsaved.isStale("d1", before))
        assertFalse(unsaved.isStale("d1", unsaved.mark()))
    }

    @Test fun oneRequestAtATimeAndARetryTakesTheNewer() {
        assertNull(unsaved.take("d1"))
        set(20)
        unsaved.change("d1", "ring", "color", JsonPrimitive("random"))
        assertTrue(unsaved.take("d1") != null)
        set(30)
        assertNull(unsaved.take("d1"))
        unsaved.retry("d1")
        assertEquals(mapOf("ring" to mapOf("brightness" to JsonPrimitive(30), "color" to JsonPrimitive("random"))), unsaved.take("d1"))
    }

    @Test fun aToyWithAPhoneIsNotANewBoard() {
        assertFalse(waitsForSetup(toy = false, mine = true, wifiSetup = false))
        assertFalse(waitsForSetup(toy = false, mine = false, wifiSetup = false))
        assertFalse(waitsForSetup(toy = true, mine = true, wifiSetup = false))
        assertTrue(waitsForSetup(toy = true, mine = false, wifiSetup = false))
        // A board to be given its Wi-Fi, a known one too.
        assertTrue(waitsForSetup(toy = false, mine = true, wifiSetup = true))
    }
}
