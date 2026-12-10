package me.lovearound.android

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/**
 * The phone as a device of its own and the 429 message (server
 * docs/superpowers/specs/2026-12-10-apps-as-devices-design.md, parts B and C).
 */
class PhoneDeviceTest {
    private val now = Instant.parse("2026-12-10T12:00:00Z")
    private val quiet = QuietHours("23:00", "08:00", "Europe/Lisbon")

    // C. The 429 message

    @Test fun tooManyWaitsAMinuteAFewMinutesOrAnHour() {
        assertEquals("Подключи заново по коду", ApiError.Status(409, "no token", "no_token").message)
        assertEquals("Устройств уже много, отключи лишние", ApiError.Status(409, "too many devices", "too_many_devices").message)
        assertEquals("Слишком много попыток, попробуй через минуту", tooManyText(1))
        assertEquals("Слишком много попыток, попробуй через минуту", tooManyText(90))
        assertEquals("Слишком много попыток, попробуй через несколько минут", tooManyText(91))
        assertEquals("Слишком много попыток, попробуй через несколько минут", tooManyText(1200))
        assertEquals("Слишком много попыток, попробуй через час", tooManyText(1201))
        assertEquals("Слишком много попыток, попробуй через час", tooManyText(null))
    }

    @Test fun anErrorOf429SaysHowLong() {
        assertEquals("Слишком много попыток, попробуй через минуту", ApiError.Status(429, "too many", "too_many", retryAfter = 30).message)
        assertEquals("Слишком много попыток, попробуй через час", ApiError.Status(429, "too many", "too_many").message)
    }

    @Test fun retryAfterComesFromTheBodyElseTheHeader() {
        assertEquals(42, retryAfterOf(JsonObject(mapOf("retry_after" to JsonPrimitive(42))), "7"))
        assertEquals(7, retryAfterOf(JsonObject(emptyMap()), "7"))
        assertEquals(7, retryAfterOf(null, " 7 "))
        assertNull(retryAfterOf(JsonObject(mapOf("retry_after" to JsonPrimitive("soon"))), "Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(retryAfterOf(null, null))
    }

    @Test fun anyoneRefusedWaitsExactlyWhatTheServerSays() {
        // 25 minutes left: as if sent 35 minutes ago.
        assertEquals(now.minusSeconds(35 * 60), AppModel.anyoneRefusedAt(now, 25 * 60))
        // Unknown: a whole hour from now, as before.
        assertEquals(now, AppModel.anyoneRefusedAt(now, null))
        // Out of range: kept within the hour.
        assertEquals(now, AppModel.anyoneRefusedAt(now, 9000))
        assertEquals(now.minusSeconds(3600), AppModel.anyoneRefusedAt(now, -5))
    }

    // B. The phone's own device

    @Test fun theRememberedDeviceIsTheAccountsOnly() {
        val stored = OwnDevice.encode("uid-a", "dev-1")
        assertEquals("dev-1", OwnDevice.idFor(stored, "uid-a"))
        assertNull(OwnDevice.idFor(stored, "uid-b"))
        assertNull(OwnDevice.idFor(stored, null))
        assertNull(OwnDevice.idFor(null, "uid-a"))
        assertNull(OwnDevice.idFor("not json", "uid-a"))
    }

    @Test fun thePhonesNameIsItsOwnElseTheModel() {
        assertEquals("Аня's Pixel", phoneName("Аня's Pixel", "Pixel 8"))
        assertEquals("Pixel 8", phoneName("  ", "Pixel 8"))
        assertEquals("Pixel 8", phoneName(null, "Pixel 8"))
        assertEquals("Android", phoneName(null, ""))
        assertEquals(64, phoneName("x".repeat(100), "Pixel").length)
    }

    @Test fun theFourSwitchesGoInOnePatch() {
        val body = PhoneSettings(receive = false, anyone = false, quietHours = quiet, pausedUntil = now.plusSeconds(3600)).change(now).body()
        assertEquals(JsonArray(emptyList()), body["capabilities"])
        assertEquals(JsonPrimitive(false), body["accept_anyone"])
        assertEquals("23:00", (body["quiet_hours"] as JsonObject)["from"].let { (it as JsonPrimitive).content })
        assertEquals(JsonPrimitive("2026-12-10T13:00:00Z"), body["paused_until"])
    }

    @Test fun anEndedPauseAndNoQuietHoursAreSentAsNull() {
        val body = PhoneSettings(receive = true, anyone = true, quietHours = null, pausedUntil = now.minusSeconds(1)).change(now).body()
        assertEquals(JsonArray(listOf(JsonPrimitive("receive"))), body["capabilities"])
        assertEquals(JsonNull, body["quiet_hours"])
        assertEquals(JsonNull, body["paused_until"])
    }

    @Test fun thePhonesEntryIsReadBack() {
        val local = PhoneSettings(receive = true, anyone = true, quietHours = null, pausedUntil = null)
        val entry = Device("p", "android", "Pixel 8", emptyList(), acceptAnyone = false, quietHours = quiet,
            pausedUntil = "2026-12-10T18:00:00Z")
        assertEquals(PhoneSettings(false, false, quiet, Instant.parse("2026-12-10T18:00:00Z")), PhoneSettings.of(entry, local, now))
        // A pause in the past is none; a missing accept_anyone keeps the local one.
        val bare = Device("p", "android", "Pixel 8", listOf("receive"), pausedUntil = "2026-12-10T08:00:00Z")
        assertEquals(PhoneSettings(true, true, null, null), PhoneSettings.of(bare, local, now))
    }

    @Test fun aPauseChangeIsAppliedToTheCard() {
        val phone = Device("p", "android", "Pixel 8", listOf("receive"))
        val paused = DeviceChange(setsPause = true, pausedUntil = now).applied(phone)
        assertEquals("2026-12-10T12:00:00Z", paused.pausedUntil)
        assertEquals(JsonNull, DeviceChange(setsPause = true, pausedUntil = null).body().jsonObject["paused_until"])
    }
}
