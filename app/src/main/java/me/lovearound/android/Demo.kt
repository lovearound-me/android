package me.lovearound.android

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId

/**
 * Screens for screenshots and UI checks: `--es demo <name>` fills the app
 * with made-up people and never touches the network. scripts/screenshots.sh
 * walks them all.
 */
class Demo(val name: String) {
    companion object {
        /** The made-up list's phone that is this one («это устройство»). */
        const val OWN_PHONE = "a1"

        val names = listOf("signin", "home", "sent", "anyone", "empty", "signal", "paused", "offHere", "notifyOff", "hints", "noGoogle",
            "book", "contact", "add", "choose", "toys", "board", "pair", "device", "deviceWho", "deviceDoes",
            "deviceBoard", "connect", "nearby", "confirmBoard", "wifi", "connected", "toyNotice",
            "deviceParts", "light", "button", "toy", "deviceBook", "devicePhone", "deviceComputer", "deviceTelegram", "deviceWatch",
            "settings", "settingsAccount", "settingsWho", "notifyLook", "notifyIntro", "how", "start",
            "verify", "verifyNeeded", "settingsUnconfirmed")

        /** A made-up name: the Russian one in Russian, the English one elsewhere. */
        fun said(russian: String, english: String) = if (Strings.lang == "ru") russian else english

        val contacts: List<Contact>
            get() = listOf(
                Contact("1", said("Мама", "Mom"), 0, true, 1, "https://lovearound.me/i/K7MXR-2QHP9"),
                Contact("2", said("Аня", "Anna"), 1, true, 2, "https://lovearound.me/i/B3NWT-8FJD4"),
                Contact("3", said("Оля", "Olivia"), 2, true, 3),
                Contact("4", said("Лёша", "Alex"), 3, true, 5),
                Contact("5", said("Петя", "Peter"), 4, true, 4),
                Contact("6", said("Бабушка", "Grandma"), 5, true, 0),
                Contact("7", said("Ваня", "John"), 6, false, 10),
                Contact("8", said("Дима", "Dan"), 7, false, 6),
                Contact("9", said("Света", "Lucy"), 8, false, 8),
            )

        val devices: List<Device>
            get() = listOf(
                Device("d1", "wearos", "Galaxy Watch", listOf("receive", "send"),
                    Instant.now().minusSeconds(300).toString(), listOf("receive", "send")),
                Device("d2", "lamp", said("Котик на полке", "Kitty on the shelf"), listOf("receive"),
                    Instant.now().minusSeconds(7200).toString(), listOf("receive"), acceptAnyone = true,
                    quietHours = QuietHours("23:00", "08:00", ZoneId.systemDefault().id)),
                Device("d3", "custom", said("Кнопка на столе", "Button on the desk"), listOf("send")),
            )

        private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(mapOf(*pairs))
        private fun v(value: String) = JsonPrimitive(value)
        private fun v(value: Int) = JsonPrimitive(value)
        private fun v(value: Boolean) = JsonPrimitive(value)

        /**
         * A board set up over Bluetooth that says what it is made of: a
         * ring of LEDs, a buzzer, a button (DemoBoardLink.about).
         */
        fun ring(id: String = "d4", name: String? = null) = Device(
            id, "custom", name ?: said("Кольцо в прихожей", "Ring in the hall"), listOf("receive", "send"),
            Instant.now().toString(), listOf("receive", "send"), acceptAnyone = true,
            setup = "bluetooth", link = "server", tz = ZoneId.systemDefault().id, book = DeviceBook.Close, online = true,
            about = DeviceAbout.from(DemoBoardLink.about), rev = "demo0",
            values = mapOf(
                "ring" to mapOf("on" to v(true), "color" to v("#E86A9A"), "brightness" to v(60), "effect" to v("heartbeat"),
                    "speed" to v(50), "duration" to v(3), "idle" to v("off")),
                "beep" to mapOf("on" to v(false), "volume" to v(40), "melody" to v("short")),
                "btn" to mapOf("press" to obj("anyone" to v(true)), "long_press" to obj("contact" to v("2")),
                    "double_press" to JsonNull, "confirm" to v(true))),
            applied = "demo0")

        /** A Bluetooth-only toy this phone talks for (ToyCenter.demoToyAbout). */
        fun band(id: String = "d5", name: String? = null) = Device(
            id, "toy", name ?: said("Браслет «Пульс»", "Pulse band"), listOf("receive"), null, listOf("receive"),
            setup = "bluetooth", link = "phone", tz = ZoneId.systemDefault().id, book = DeviceBook.Close,
            about = DeviceAbout.from(ToyCenter.demoToyAbout), rev = "demo0",
            values = mapOf(
                "buzz" to mapOf("on" to v(true), "strength" to v(60), "pattern" to v("heartbeat")),
                "led" to mapOf("on" to v(true), "color" to v("random"), "duration" to v(3))),
            applied = "demo0", battery = 64)

        /** The made-up devices with the two that say what they are made of. */
        /** What signs in as the person: phones, computers, Telegram (each kind's card). */
        val apps: List<Device>
            get() = listOf(
                Device(OWN_PHONE, "android", "Pixel 8", listOf("receive"), Instant.now().minusSeconds(60).toString(), listOf("receive"), acceptAnyone = true),
                Device("a2", "ios", "iPhone", listOf("receive"), Instant.now().minusSeconds(7200).toString(), listOf("receive"), acceptAnyone = true,
                    quietHours = QuietHours("23:00", "08:00", ZoneId.systemDefault().id),
                    pausedUntil = Instant.now().plusSeconds(4 * 3600).toString()),
                Device("a3", "macos", "MacBook", listOf("receive"), Instant.now().minusSeconds(30).toString(), listOf("receive"), acceptAnyone = true, online = true),
                Device("a4", "windows", said("Рабочий ноутбук", "Work laptop"), listOf("receive"), Instant.now().minusSeconds(86400).toString(), listOf("receive"), online = false),
                Device("a5", "telegram", "Telegram", emptyList(), null, listOf("receive"), acceptAnyone = true, blocked = true),
            )

        val allDevices: List<Device> get() = apps + devices + ring() + band()
    }

    fun apply(model: AppModel) {
        val people = contacts
        when (name) {
            "signin" -> model.demoSet(signedIn = false, contacts = emptyList())
            "sent" -> {
                model.demoSet(signedIn = true, contacts = people)
                model.scope.launch { delay(1600); model.send(people[1]) }
            }
            "anyone" -> {
                model.demoSet(signedIn = true, contacts = people)
                model.scope.launch { delay(1600); model.sendToAnyone(androidx.compose.ui.graphics.Color(0xFFD99A1E)) }
            }
            "empty" -> model.demoSet(signedIn = true, contacts = emptyList())
            "start" -> model.demoSet(signedIn = true, contacts = listOf(people[1]), starting = true, sharedLoveId = true)
            "how" -> { model.demoSet(signedIn = true, contacts = people); model.demoShowHowItWorks() }
            "paused" -> model.demoSet(signedIn = true, contacts = people, pausedUntil = AppModel.FOREVER)
            "offHere" -> model.demoSet(signedIn = true, contacts = people, receiveHere = false)
            "notifyOff" -> model.demoSet(signedIn = true, contacts = people, notificationsAllowed = false)
            // Every hint at once but the notifications': quiet hours now, battery, Bluetooth, a lamp gone quiet, Telegram blocked.
            "hints" -> {
                val now = java.time.LocalTime.now()
                val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                val quiet = QuietHours(now.minusHours(1).format(fmt), now.plusHours(2).format(fmt), ZoneId.systemDefault().id)
                val lost = allDevices.map {
                    if (it.id == "d2") it.copy(online = false, lastSeenAt = Instant.now().minusSeconds(9 * 3600).toString()) else it
                }
                model.demoSet(signedIn = true, contacts = people, devices = lost, quietHours = quiet,
                    backgroundRestricted = true, bluetoothOff = true)
            }
            "noGoogle" -> model.demoSet(signedIn = true, contacts = people, noGoogle = true, notificationsAllowed = false)
            "signal" -> {
                model.demoSet(signedIn = true, contacts = people)
                model.scope.launch { delay(400); model.showSignal() }
            }
            "notifyIntro" -> { model.demoSet(signedIn = true, contacts = people); model.demoShowNotifyIntro() }
            // «Проверь почту»: just made (with «Позже»), and refused by the server (without).
            "verify", "verifyNeeded" -> { model.demoSet(signedIn = true, contacts = people); model.demoShowVerify(needed = name == "verifyNeeded") }
            "settingsUnconfirmed" -> {
                model.demoSet(signedIn = true, contacts = people, tab = AppModel.Tab.Settings)
                model.settingsPath = listOf(AppModel.SettingsPage.Account)
                model.demoUnconfirmed()
            }
            "book" -> model.demoSet(signedIn = true, contacts = people, tab = AppModel.Tab.Book)
            "contact" -> { model.demoSet(signedIn = true, contacts = people, tab = AppModel.Tab.Book); model.editing = people[1] }
            "add" -> { model.demoSet(signedIn = true, contacts = people, tab = AppModel.Tab.Book); model.adding = "https://lovearound.me/i/B3NWT-8FJD4" }
            "choose" -> { model.demoSet(signedIn = true, contacts = people); model.choosingClose = true }
            "toys" -> model.demoSet(signedIn = true, contacts = people, devices = allDevices, tab = AppModel.Tab.Toys)
            // A tester's walk («Посмотреть на примере»): the board and the toy are still to be connected.
            "sample" -> model.demoSet(signedIn = true, contacts = people, devices = devices, tab = AppModel.Tab.Toys)
            "board" -> { model.demoSet(signedIn = true, contacts = people, devices = allDevices, tab = AppModel.Tab.Toys); model.toysPath = listOf("new-board") }
            "pair" -> { model.demoSet(signedIn = true, contacts = people, devices = allDevices, tab = AppModel.Tab.Toys); model.pairing = "482913" }
            "connect", "nearby", "confirmBoard", "wifi", "connected", "toyNotice" -> {
                model.demoSet(signedIn = true, contacts = people, devices = allDevices, tab = AppModel.Tab.Toys)
                model.connecting = AppModel.Connecting(demoStep = name)
            }
            "deviceParts", "light", "button", "deviceBook" -> {
                model.demoSet(signedIn = true, contacts = people, devices = allDevices, tab = AppModel.Tab.Toys)
                model.toysPath = listOf("d4") + when (name) {
                    "light" -> listOf("d4/part/ring"); "button" -> listOf("d4/part/btn"); "deviceBook" -> listOf("d4/book"); else -> emptyList()
                }
            }
            "toy" -> {
                model.demoSet(signedIn = true, contacts = people, devices = allDevices, tab = AppModel.Tab.Toys)
                model.toysPath = listOf("d5")
            }
            "device", "deviceWho", "deviceDoes" -> {
                model.demoSet(signedIn = true, contacts = people, devices = devices, tab = AppModel.Tab.Toys)
                model.toysPath = listOf("d2") + when (name) { "deviceWho" -> listOf("d2/who"); "deviceDoes" -> listOf("d2/does"); else -> emptyList() }
            }
            "devicePhone", "deviceComputer", "deviceTelegram", "deviceWatch" -> {
                model.demoSet(signedIn = true, contacts = people, devices = allDevices, tab = AppModel.Tab.Toys)
                model.toysPath = listOf(when (name) { "devicePhone" -> "a2"; "deviceComputer" -> "a3"; "deviceTelegram" -> "a5"; else -> "d1" })
            }
            "deviceBoard" -> {
                model.demoSet(signedIn = true, contacts = people, devices = devices, tab = AppModel.Tab.Toys)
                model.toysPath = listOf("d3")
            }
            "settings", "settingsAccount", "settingsWho", "notifyLook" -> {
                val quiet = if (name == "settingsWho") QuietHours("23:00", "08:00", ZoneId.systemDefault().id) else null
                model.demoSet(signedIn = true, contacts = people, tab = AppModel.Tab.Settings, quietHours = quiet)
                model.settingsPath = when (name) {
                    "settingsWho" -> listOf(AppModel.SettingsPage.Who)
                    "notifyLook" -> listOf(AppModel.SettingsPage.Look)
                    "settingsAccount" -> listOf(AppModel.SettingsPage.Account)
                    else -> emptyList()
                }
            }
            else -> model.demoSet(signedIn = true, contacts = people)
        }
    }
}
