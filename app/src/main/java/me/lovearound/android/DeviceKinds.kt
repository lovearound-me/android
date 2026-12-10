package me.lovearound.android

import android.text.format.DateUtils
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * The kinds of device as every app shows them: the group in «Устройства», the icon and the
 * kind's name, the status line and what its card holds. The other apps copy this model
 * (server docs/superpowers/specs/2026-12-10-device-cards-design.md).
 */

/** «Приложения» sign in as the person and have no token; «Часы, лампы, платы» are the rest. */
enum class DeviceGroup { Apps, Things }

enum class KindIcon { Phone, Watch, Laptop, Monitor, Telegram, Lamp, Board, Chip }

enum class CardSection { Parts, Receive, Who, Book, Does, Name, Link, Token, Check }

/** «Убрать из списка» (it comes back by itself), «Отвязать Telegram», «Отключить». */
enum class Removal { Hide, Unlink, Disconnect }

data class KindInfo(val group: DeviceGroup, val icon: KindIcon, val name: String)

private val APPS = setOf("ios", "android", "macos", "windows", "linux", "telegram")
private val WATCHES = setOf("watch", "watchos", "wearos")
private val COMPUTERS = setOf("macos", "windows", "linux")
private val PHONES = setOf("ios", "android")

fun kindInfo(kind: String?): KindInfo = when (kind) {
    "ios" -> KindInfo(DeviceGroup.Apps, KindIcon.Phone, "iPhone")
    "android" -> KindInfo(DeviceGroup.Apps, KindIcon.Phone, tr("Телефон Android"))
    "macos" -> KindInfo(DeviceGroup.Apps, KindIcon.Laptop, "Mac")
    "windows" -> KindInfo(DeviceGroup.Apps, KindIcon.Monitor, "Windows")
    "linux" -> KindInfo(DeviceGroup.Apps, KindIcon.Monitor, "Linux")
    "telegram" -> KindInfo(DeviceGroup.Apps, KindIcon.Telegram, "Telegram")
    "watchos" -> KindInfo(DeviceGroup.Things, KindIcon.Watch, "Apple Watch")
    "wearos" -> KindInfo(DeviceGroup.Things, KindIcon.Watch, tr("Часы Wear OS"))
    "watch" -> KindInfo(DeviceGroup.Things, KindIcon.Watch, tr("Часы"))
    "lamp" -> KindInfo(DeviceGroup.Things, KindIcon.Lamp, tr("Лампа"))
    "toy" -> KindInfo(DeviceGroup.Things, KindIcon.Lamp, tr("Игрушка"))
    "custom" -> KindInfo(DeviceGroup.Things, KindIcon.Board, tr("Своя плата"))
    else -> KindInfo(DeviceGroup.Things, KindIcon.Chip, tr("Устройство"))
}

val Device.isPhone: Boolean get() = kind in PHONES
val Device.isComputer: Boolean get() = kind in COMPUTERS
val Device.isTelegram: Boolean get() = kind == "telegram"
val Device.isWatch: Boolean get() = kind in WATCHES

/** When a phone's pause ends, if it is still ahead. */
fun pausedTill(device: Device, now: Instant = Instant.now()): Instant? =
    device.pausedUntil?.let { runCatching { Instant.parse(it) }.getOrNull() }?.takeIf { it.isAfter(now) }

fun hhmm(at: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(at)

/** «5 минут назад», in the app's language. */
fun agoText(at: Instant): String =
    DateUtils.getRelativeTimeSpanString(at.toEpochMilli(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

private fun doesWord(device: Device): String = when {
    device.receives && device.sends -> tr("принимает и отправляет")
    device.receives -> tr("принимает")
    device.sends -> tr("отправляет")
    else -> tr("не принимает")
}

/** The device of the app this runs in (`ownId`: its remembered id). */
fun isOwn(device: Device, ownId: String?): Boolean = ownId != null && device.id == ownId

/**
 * What follows «<kind name> · » in the list: the first of these that applies. The app's own
 * device says «это устройство», shown in the ok style.
 */
fun statusLine(device: Device, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
               ownId: String? = null, ago: (Instant) -> String = ::agoText): String = when {
    isOwn(device, ownId) -> tr("это устройство")
    device.isPhone -> pausedTill(device, now)?.let { tr("на паузе до {time}", "time" to hhmm(it, zone)) } ?: doesWord(device)
    device.isTelegram -> if (device.blocked == true) tr("Не принимает: бот заблокирован") else doesWord(device)
    device.isComputer -> when {
        device.online == true -> tr("в сети")
        device.lastSeenAt != null -> runCatching { Instant.parse(device.lastSeenAt) }.getOrNull()
            ?.let { tr("был в сети {ago}", "ago" to ago(it)) } ?: tr("ещё не подключался")
        else -> tr("ещё не подключался")
    }
    else -> doesWord(device)
}

/** The card's rows, in order. */
fun sections(device: Device): List<CardSection> {
    if (kindInfo(device.kind).group == DeviceGroup.Apps) return listOf(CardSection.Receive, CardSection.Who, CardSection.Name)
    val about = device.about
    return buildList {
        if (about != null && about.shownParts.isNotEmpty()) add(CardSection.Parts)
        add(CardSection.Who)
        if (device.isWatch || (about != null && device.may("send"))) add(CardSection.Book)
        add(CardSection.Does)
        add(CardSection.Name)
        if (device.bluetoothSetup) add(CardSection.Link)
        if (!device.paired && !device.isWatch) add(CardSection.Token)
        if (about != null) add(CardSection.Check)
    }
}

/** How the card takes the device away; none for the app's own device. */
fun removal(device: Device, ownId: String? = null): Removal? = when {
    isOwn(device, ownId) -> null
    device.isTelegram -> Removal.Unlink
    kindInfo(device.kind).group == DeviceGroup.Apps -> Removal.Hide
    else -> Removal.Disconnect
}

/** The list by group, «Приложения» first, each in the server's order; empty groups are left out. */
fun groups(devices: List<Device>): List<Pair<DeviceGroup, List<Device>>> =
    DeviceGroup.entries.map { group -> group to devices.filter { kindInfo(it.kind).group == group } }.filter { it.second.isNotEmpty() }
