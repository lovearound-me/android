package me.lovearound.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class HintsTest {
    private val now = Instant.parse("2026-12-10T20:00:00Z")
    private fun ago(hours: Long) = now.minusSeconds(hours * 3600).toString()
    private fun lamp(id: String, seen: String?, online: Boolean? = false, caps: List<String> = listOf("receive")) =
        Device(id, "lamp", id, caps, seen, caps, online = online)

    @Test fun aLampOutOfTouchForHoursIsLost() {
        val devices = listOf(
            lamp("gone", ago(7)),
            lamp("justNow", ago(1)),
            lamp("online", ago(30), online = true),
            lamp("neverSeen", null),
            lamp("sendsOnly", ago(30), caps = listOf("send")),
        )
        assertEquals(listOf("gone"), lostDevices(devices, now).map { it.id })
    }

    @Test fun appsWatchesAndPhoneToysAreNeverLost() {
        val devices = listOf(
            Device("laptop", "windows", "laptop", listOf("receive"), ago(48), online = false),
            Device("watch", "wearos", "watch", listOf("receive"), ago(48), online = false),
            Device("band", "toy", "band", listOf("receive"), ago(48), link = "phone", online = false),
        )
        assertEquals(emptyList<Device>(), lostDevices(devices, now))
    }

    @Test fun telegramBlockedIsFound() {
        val tg = Device("tg", "telegram", "Telegram", emptyList(), null, listOf("receive"), blocked = true)
        assertEquals("tg", blockedTelegram(listOf(lamp("l", ago(1)), tg))?.id)
        assertNull(blockedTelegram(listOf(tg.copy(blocked = false))))
    }
}
