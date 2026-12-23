package me.lovearound.android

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
    private fun set(value: Int) = unsaved.change("d1", "ring", "brightness", JsonPrimitive(value))
    private fun got(answer: Device, shown: Device? = null, mark: Map<String, Int> = unsaved.mark()) = unsaved.settled(answer, shown, mark)

    @Test fun aListKeepsWhatWaitsAndWhatIsOnItsWay() {
        assertEquals(lamp(50), got(lamp(50)))
        set(20)
        assertEquals(lamp(20), got(lamp(50)))
        unsaved.take("d1")
        assertEquals(lamp(20), got(lamp(50)))
        set(30)
        assertEquals(lamp(30), got(lamp(50)))
        // Another device, and other settings of this one, are the server's.
        assertEquals(lamp(50).copy(id = "d2"), got(lamp(50).copy(id = "d2")))
        assertEquals("Ночник", got(lamp(50, name = "Ночник")).name)
    }

    @Test fun nullOnItsWayStaysTheDefault() {
        unsaved.change("d1", "ring", "brightness", JsonNull)
        unsaved.take("d1")
        assertEquals(lamp(null), got(lamp(50)))
    }

    /** Asked for before the save, come after it. */
    @Test fun aListOlderThanASaveKeepsItsValues() {
        val asked = unsaved.mark()
        set(20)
        unsaved.take("d1")
        unsaved.saved("d1")
        assertEquals(lamp(20, "r2", "Ночник"), got(lamp(50, "r1", "Ночник"), lamp(20, "r2"), asked))
        // The next one is asked for after it: the server's word.
        assertEquals(lamp(70, "r3"), got(lamp(70, "r3"), lamp(20, "r2")))
    }

    @Test fun aRefusedValueIsForgotten() {
        set(20)
        unsaved.take("d1")
        unsaved.refused("d1")
        assertEquals(lamp(50), got(lamp(50), lamp(20)))
        assertFalse(unsaved.has("d1"))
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
