package me.lovearound.android

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** The kinds of device as every app shows them (server docs/superpowers/specs/2026-12-10-device-cards-design.md). */
class DeviceKindsTest {
    private val now = Instant.parse("2026-12-10T12:00:00Z")
    private val utc = ZoneId.of("UTC")
    private fun status(device: Device) = statusLine(device, now, utc) { "AGO" }
    private fun device(kind: String?, caps: List<String> = listOf("receive"), pausedUntil: String? = null,
                       blocked: Boolean? = null, online: Boolean? = null, lastSeenAt: String? = null) =
        Device("x", kind, "Name", caps, lastSeenAt = lastSeenAt, online = online, pausedUntil = pausedUntil, blocked = blocked)

    @Test fun kindsHaveTheirGroupIconAndName() {
        assertEquals(KindInfo(DeviceGroup.Apps, KindIcon.Phone, "iPhone"), kindInfo("ios"))
        assertEquals(KindInfo(DeviceGroup.Apps, KindIcon.Phone, "Телефон Android"), kindInfo("android"))
        assertEquals(KindInfo(DeviceGroup.Apps, KindIcon.Laptop, "Mac"), kindInfo("macos"))
        assertEquals(KindInfo(DeviceGroup.Apps, KindIcon.Monitor, "Linux"), kindInfo("linux"))
        assertEquals(KindInfo(DeviceGroup.Apps, KindIcon.Telegram, "Telegram"), kindInfo("telegram"))
        assertEquals(KindInfo(DeviceGroup.Things, KindIcon.Watch, "Apple Watch"), kindInfo("watchos"))
        assertEquals(KindInfo(DeviceGroup.Things, KindIcon.Watch, "Часы Wear OS"), kindInfo("wearos"))
        assertEquals(KindInfo(DeviceGroup.Things, KindIcon.Watch, "Часы"), kindInfo("watch"))
        assertEquals(KindInfo(DeviceGroup.Things, KindIcon.Board, "Своя плата"), kindInfo("custom"))
    }

    @Test fun anUnknownKindIsADevice() {
        assertEquals(KindInfo(DeviceGroup.Things, KindIcon.Chip, "Устройство"), kindInfo("fridge"))
        assertEquals(KindInfo(DeviceGroup.Things, KindIcon.Chip, "Устройство"), kindInfo(null))
    }

    @Test fun aPausedPhoneSaysUntilWhen() {
        assertEquals("на паузе до 18:00", status(device("ios", pausedUntil = "2026-12-10T18:00:00Z")))
    }

    @Test fun aPauseInThePastOrUnreadableIsNoPause() {
        assertEquals("принимает", status(device("ios", pausedUntil = "2026-12-10T08:00:00Z")))
        assertEquals("принимает", status(device("android", pausedUntil = "soon")))
        assertEquals("не принимает", status(device("android", caps = emptyList())))
    }

    @Test fun telegramSaysWhenTheBotIsBlocked() {
        assertEquals("Не принимает: бот заблокирован", status(device("telegram", caps = emptyList(), blocked = true)))
        assertEquals("принимает", status(device("telegram", blocked = false)))
    }

    @Test fun aComputerSaysOnlineOrWhenItWas() {
        assertEquals("в сети", status(device("macos", online = true)))
        assertEquals("был в сети AGO", status(device("windows", online = false, lastSeenAt = "2026-12-09T12:00:00Z")))
        assertEquals("ещё не подключался", status(device("linux")))
    }

    @Test fun aWatchIsNeverOnline() {
        val watch = device("watchos", caps = listOf("receive", "send"), online = true)
        assertEquals("принимает и отправляет", status(watch))
    }

    @Test fun cardsShowWhatTheKindCanDo() {
        val apps = listOf(CardSection.Receive, CardSection.Who, CardSection.Name)
        assertEquals(apps, sections(device("ios")))
        assertEquals(apps, sections(device("macos")))
        assertEquals(apps, sections(device("telegram")))
        assertEquals(listOf(CardSection.Who, CardSection.Book, CardSection.Does, CardSection.Name), sections(device("wearos")))
        val unknown = sections(device("fridge"))
        assertTrue(CardSection.Who in unknown && CardSection.Name in unknown)
        assertFalse(CardSection.Receive in unknown)
    }

    @Test fun whoIsInTheListIsOnEveryDeviceThatCanUseIt() {
        fun shows(link: String?, parts: String? = null) = CardSection.Book in sections(device("lamp").copy(
            link = link, about = parts?.let { DeviceAbout.from(Json.parseToJsonElement("""{"parts":[$it]}""")) }))
        assertTrue(shows(null) && shows("server", """{"kind":"light"}"""))
        assertTrue(shows("phone", """{"kind":"screen"}""") && shows("phone", """{"kind":"button","targets":["favorites"]}"""))
        assertFalse(shows("phone", """{"kind":"light"},{"kind":"button"}""") || shows("phone"))
    }

    @Test fun removalIsWordedByKind() {
        assertEquals(Removal.Hide, removal(device("ios")))
        assertEquals(Removal.Hide, removal(device("macos")))
        assertEquals(Removal.Unlink, removal(device("telegram")))
        assertEquals(Removal.Disconnect, removal(device("lamp")))
        assertEquals(Removal.Disconnect, removal(device("watchos")))
    }

    @Test fun theOwnPhoneIsThisDevice() {
        val mine = device("android", pausedUntil = "2026-12-10T18:00:00Z")
        assertEquals("это устройство", statusLine(mine, now, utc, ownId = "x") { "AGO" })
        assertEquals("на паузе до 18:00", statusLine(mine, now, utc, ownId = "other") { "AGO" })
    }

    @Test fun theOwnPhoneCannotBeRemovedFromItsCard() {
        assertNull(removal(device("android"), ownId = "x"))
        assertEquals(Removal.Hide, removal(device("android"), ownId = "other"))
    }

    @Test fun groupsKeepTheServersOrderAndDropEmptyOnes() {
        val lamp = device("lamp").copy(id = "l")
        val board = device("custom").copy(id = "b")
        assertEquals(listOf(DeviceGroup.Things to listOf(lamp, board)), groups(listOf(lamp, board)))
        val mac = device("macos").copy(id = "m")
        assertEquals(listOf(DeviceGroup.Apps to listOf(mac), DeviceGroup.Things to listOf(lamp)), groups(listOf(lamp, mac)))
    }
}
