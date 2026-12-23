package me.lovearound.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a night light comes back with, kept on this phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NightLightsTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("night", Context.MODE_PRIVATE)
    private val honey = buildJsonObject { put("color", "#E5A93B"); put("brightness", 20) }

    @Test fun eachLightHasItsOwnAndARestartKeepsIt() {
        NightLights(prefs).remember("d1", "ring", honey)
        assertEquals(honey, NightLights(prefs).last("d1", "ring"))
        assertNull(NightLights(prefs).last("d1", "strip"))
        assertNull(NightLights(prefs).last("d2", "ring"))
    }

    @Test fun aRemovedDeviceAndASignOutForgetIt() {
        val lights = NightLights(prefs)
        lights.remember("d1", "ring", honey)
        lights.remember("d10", "ring", honey)
        lights.loaded(listOf(Device("d10", name = "Кольцо")))
        assertNull(lights.last("d1", "ring"))
        assertEquals(honey, lights.last("d10", "ring"))
        lights.clear()
        assertNull(lights.last("d10", "ring"))
    }

    @Test fun whatCannotBeReadIsNothing() {
        prefs.edit().putString("nightLights", "{oops").commit()
        assertNull(NightLights(prefs).last("d1", "ring"))
    }
}
