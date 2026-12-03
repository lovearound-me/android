package me.lovearound.android

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.JsonPrimitive
import me.lovearound.android.ui.ConnectFlow
import me.lovearound.android.ui.ConnectStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * «Подключить устройство» walked on the made-up account of «Посмотреть на
 * примере»: the same steps as with a real board and toy, with the made-up
 * ones of DemoBoardLink and ToyCenter's demo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectFlowTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val model = AppModel(context, Demo("sample"), isSample = true)

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun search(): ConnectFlow {
        val flow = ConnectFlow(model, context, null)
        flow.path = listOf(ConnectStep.Nearby)
        model.toys.search()
        idle(1000)
        assertEquals(2, model.toys.found.size)
        return flow
    }

    @Test fun aBoardJoinsWifiAndOnlyThenIsMade() {
        val before = model.devices.size
        val flow = search()
        flow.pick(model.toys.found.first { !it.toy })
        idle(1000)
        assertEquals(ConnectStep.Confirm, flow.path.last())
        assertEquals("heart-ring", flow.name)
        assertTrue(flow.offersChoice)
        assertFalse(flow.asToy)

        flow.path = flow.path + ConnectStep.Wifi
        flow.lookForNetworks()
        idle(600)
        assertEquals("Casa-Lisboa", flow.ssid)
        assertTrue(flow.chosenSecured)

        // A wrong password: back on the Wi-Fi step, nothing in the account.
        flow.password = "not-this-one"
        flow.connectBoard()
        assertTrue(flow.busy)
        idle(1000)
        assertEquals(ConnectStep.Wifi, flow.path.last())
        assertNotNull(flow.wifiProblem)
        assertEquals(before, model.devices.size)

        flow.password = DemoBoardLink.PASSWORD
        flow.connectBoard()
        idle(4000)
        assertNull(flow.failed)
        assertTrue(flow.finished)
        assertFalse(flow.busy)
        val made = flow.made!!
        assertEquals(before + 1, model.devices.size)
        assertEquals(true, made.online)
        assertFalse(made.throughPhone)
        assertEquals("Casa-Lisboa", model.wifiName(made.id))
        assertEquals(listOf("ring", "beep", "btn"), made.about!!.shownParts.map { it.id })
    }

    @Test fun aToyIsPairedAndTalkedForByThisPhone() {
        val flow = search()
        flow.pick(model.toys.found.first { it.toy })
        assertEquals(ConnectStep.ToyNotice, flow.path.last())
        flow.pairToy()
        idle(900)
        assertEquals(ConnectStep.Confirm, flow.path.last())
        assertTrue(flow.asToy)
        assertFalse(flow.offersChoice)
        flow.connectToy()
        idle(500)
        assertTrue(flow.finished)
        val made = flow.made!!
        assertTrue(made.throughPhone)
        assertTrue(made.id in model.toys.near)
        assertEquals(listOf("buzz", "led"), made.about!!.shownParts.map { it.id })
    }

    @Test fun aBoardThatCanDoBothGoesThroughThePhone() {
        val flow = search()
        flow.pick(model.toys.found.first { !it.toy })
        idle(1000)
        flow.throughPhone = true
        assertTrue(flow.asToy)
        flow.connectThroughPhone()
        idle(4000)
        assertNull(flow.failed)
        assertTrue(flow.finished)
        assertTrue(flow.made!!.throughPhone)
    }

    @Test fun closingThePagesLetsGoOfTheLink() {
        var closed = 0
        val pages = AppModel.Connecting().also { it.onClose = { closed += 1 } }
        model.connecting = pages
        // Drawn again (the phone was turned): the same pages, nothing let go.
        model.connecting = pages
        assertEquals(0, closed)
        model.connecting = null
        assertEquals(1, closed)
    }

    @Test fun aLongMessageNeverOutgrowsACharacteristic() {
        // Android 14 and newer agree on 517 with a toy that offers it.
        val chunks = ToyFrames.split(ByteArray(3000) { 'a'.code.toByte() }, minOf(517 - 3, ToyFrames.MAX_VALUE))
        assertTrue(chunks.all { it.size <= 512 })
        assertEquals(3000, chunks.sumOf { it.size - 1 })
    }

    @Test fun aChangedValueWaitsForTheDevice() {
        val ring = Demo.ring()
        model.devices = model.devices + ring
        val part = ring.about!!.shownParts.first()
        model.setValue(ring.id, part, "brightness", JsonPrimitive(20))
        val changed = model.devices.first { it.id == ring.id }
        assertEquals(20, changed.value(part, "brightness").asInt)
        assertFalse(changed.isApplied)
        idle(1000)
        assertTrue(model.devices.first { it.id == ring.id }.isApplied)
    }
}
