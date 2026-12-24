package me.lovearound.android

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

// Device protocol v1 on the model: values and «Пробное сердечко», the steps of a
// setup over Bluetooth, and the Bluetooth-only toys this phone talks for.
// The iPhone app's DeviceModel.swift.

// Values

/**
 * A setting changed on a part's page: shown at once, sent a moment later,
 * so a dragged slider sends once (the server takes 10 a minute per device).
 * `JsonNull` is back to the default.
 */
fun AppModel.setValue(id: String, part: DevicePart, setting: String, value: JsonElement) {
    if (devices.none { it.id == id }) return
    devices = devices.map { if (it.id == id) it.with(part.id, setting, value) else it }
    if (demo != null) {
        demoApply(id)
        return
    }
    unsaved.change(id, part.id, setting, value)
    // What the page shows is no longer what the server has or the device
    // confirmed: without a `rev` it goes to no toy, also after a refusal or a
    // restart, until the server's own values are read.
    devices = devices.map { if (it.id == id) it.copy(rev = null, applied = null) else it }
    sendValues(id, 600)
}

private fun AppModel.sendValues(id: String, after: Long) {
    valueWaits[id]?.cancel()
    valueWaits[id] = scope.launch {
        delay(after)
        // Not this job's own work: a newer change cancels the wait, and
        // must not cancel a request on its way.
        scope.launch { flushValues(id) }
    }
}

/** Sends what waits for `id`, one request at a time. */
suspend fun AppModel.flushValues(id: String) {
    if (unsaved.isSending(id)) {
        sendValues(id, 300)
        return
    }
    val sending = unsaved.take(id) ?: return
    val mark = unsaved.mark()
    try {
        val answer = api.setDeviceValues(id, sending)
        // Signed out or removed meanwhile: the answer is about nothing here.
        if (unsaved.isOver(mark) || devices.none { it.id == id }) return
        val stale = unsaved.isStale(id, mark)
        unsaved.saved(id)
        if (stale) {
            // The card's other fields may be older than a change to them saved meanwhile: the list knows.
            scope.launch { loadDevices() }
            return
        }
        // What changed meanwhile stays on top of the server's answer.
        val updated = unsaved.settled(answer)
        replace(updated)
        if (updated.throughPhone) writeSettings(updated)
    } catch (e: Exception) {
        if (unsaved.isOver(mark) || devices.none { it.id == id }) {
            // Nothing to say or to send again.
        } else if (e is AuthError && e.endsSession) {
            signOut()
        } else if (e is ApiError && e.status == 429) {
            // Too many in a minute: the same values, with anything newer, a little later.
            unsaved.retry(id)
            sendValues(id, 6000)
        } else {
            unsaved.refused(id)
            show(tr("Не получилось сохранить"), failed = true)
            scope.launch { loadDevices() }
        }
    } finally {
        // Whatever ended it, the next change can be sent.
        if (!unsaved.isOver(mark)) unsaved.refused(id)
    }
}

/** «Пробное сердечко»: a heart on that one device, as it is set now. */
suspend fun AppModel.preview(device: Device) {
    if (demo != null) {
        show(tr("Сердечко ушло на устройство"))
        return
    }
    val mark = unsaved.mark()
    val refusals = unsaved.refusals(device.id)
    valueWaits.remove(device.id)?.cancel()
    // The heart goes after every change, the one on its way and those behind it, but not long after the tap.
    scope.launch { flushValues(device.id) }
    withTimeoutOrNull(8000) { while (unsaved.has(device.id)) delay(100) }
    // Not as the page showed it: the refusal has said so itself.
    if (unsaved.isOver(mark) || unsaved.refusals(device.id) != refusals) return
    if (unsaved.has(device.id)) {
        show(tr("Не получилось, попробуй ещё раз"), failed = true)
        return
    }
    if (devices.none { it.id == device.id }) return
    if (device.throughPhone) {
        // The server can't reach a toy: this phone shows it itself.
        if (toys.send(buildJsonObject { put("type", "preview") }, device.id)) show(tr("Сердечко ушло на устройство"))
        else show(tr("Игрушки нет рядом с телефоном"), failed = true)
        return
    }
    try {
        api.previewDevice(device.id)
        show(tr("Сердечко ушло на устройство"))
    } catch (e: ApiError) {
        when {
            e.kind == "offline" -> show(tr("Устройство сейчас не в сети"), failed = true)
            e.kind == "no_about" -> show(tr("Устройство не рассказало, что в нём можно настроить"), failed = true)
            // Once a second: the tap before this one is still on its way.
            e.status == 429 -> {}
            else -> show(tr("Не получилось, попробуй ещё раз"), failed = true)
        }
    } catch (e: AuthError) {
        if (e.endsSession) signOut() else show(tr("Не получилось, попробуй ещё раз"), failed = true)
    } catch (e: Exception) {
        show(tr("Не получилось, попробуй ещё раз"), failed = true)
    }
}

fun AppModel.replace(device: Device) {
    devices = if (devices.any { it.id == device.id }) devices.map { if (it.id == device.id) device else it } else devices + device
}

/** A demo's device takes a change at once: the yellow line shows for a moment, then the green one. */
private fun AppModel.demoApply(id: String) {
    demoRevision += 1
    val rev = "demo$demoRevision"
    devices = devices.map { if (it.id == id) it.copy(rev = rev) else it }
    scope.launch {
        delay(900)
        devices = devices.map { if (it.id == id && it.rev == rev) it.copy(applied = rev) else it }
    }
}

// Setup over Bluetooth

private fun AppModel.kept(key: String): Map<String, String> = prefs.getString(key, null)?.let {
    runCatching { json.parseToJsonElement(it).jsonObject.mapValues { e -> e.value.asText ?: "" } }.getOrNull()
} ?: emptyMap()

private fun AppModel.keep(key: String, id: String, value: String?) {
    val all = kept(key).toMutableMap()
    if (value == null) all.remove(id) else all[id] = value
    prefs.edit().putString(key, JsonObject(all.mapValues { JsonPrimitive(it.value) }).toString()).apply()
}

/** The Wi-Fi a board was given from this phone: the server never learns it, so only this phone can show it. */
fun AppModel.wifiName(id: String): String? = kept("deviceWifi")[id]

fun AppModel.rememberWifi(id: String, ssid: String?) = keep("deviceWifi", id, ssid)

private fun wants(about: JsonObject): List<String> =
    ((about["wants"] as? JsonArray)?.mapNotNull { it.asText } ?: listOf("receive")).filter { it == "receive" || it == "send" }

/**
 * The board has joined Wi-Fi: only now is it made on the server, so a
 * wrong password leaves nothing in the account. Its token goes to it over
 * Bluetooth and is never shown.
 */
suspend fun AppModel.makeBoard(name: String, about: JsonObject): Pair<Device, String> {
    val wants = wants(about)
    if (demo != null) {
        val device = Demo.ring(UUID.randomUUID().toString(), name)
            .copy(capabilities = wants, requestedCapabilities = wants, online = false, applied = null)
        devices = devices + device
        return device to "dev_demo_7Hq2kLx9WbN4sP0aZr"
    }
    val made = api.addBluetoothBoard(name, wants)
    replace(made.first)
    return made
}

/**
 * Waits for the board's first connection to the server: `online` in the
 * list, asked every two seconds (the `sync devices` hint refreshes the
 * list too). False after `timeout`.
 */
suspend fun AppModel.waitOnline(id: String, timeout: Long = 75_000): Boolean {
    if (demo != null) {
        delay(1400)
        devices = devices.map {
            if (it.id == id) it.copy(online = true, applied = it.rev, lastSeenAt = Instant.now().toString()) else it
        }
        return true
    }
    val start = System.currentTimeMillis()
    while (System.currentTimeMillis() - start < timeout) {
        delay(2000)
        loadDevices()
        if (devices.firstOrNull { it.id == id }?.online == true) return true
    }
    return false
}

/** A setup that didn't finish leaves nothing in the account. */
suspend fun AppModel.dropUnfinished(id: String) {
    if (demo == null) runCatching { api.deleteDevice(id) }
    unsaved.forget(id)
    devices = devices.filter { it.id != id }
    rememberWifi(id, null)
}

/**
 * A Bluetooth-only toy joins: made on the server without a token, its
 * `about` posted for it, its settings written to it. `peripheral` is its
 * Bluetooth address.
 */
suspend fun AppModel.makeToy(name: String, about: JsonObject, peripheral: String): Device {
    val wants = wants(about)
    if (demo != null) {
        val device = Demo.band(UUID.randomUUID().toString(), name)
        devices = devices + device
        toys.adopt(peripheral, device.id)
        return device
    }
    val device = api.addToy(name, wants)
    replace(device)
    toys.adopt(peripheral, device.id)
    try {
        val settings = api.putToyAbout(device.id, about)
        keepToyAbout(device.id, about)
        if (settings.isNotEmpty()) toys.send(settings, device.id)
    } catch (e: Exception) {
        toys.forget(device.id)
        dropUnfinished(device.id)
        throw e
    }
    loadDevices()
    return devices.firstOrNull { it.id == device.id } ?: device
}

// Bluetooth-only toys

fun AppModel.listenToToys() {
    toys.onAbout = { device, about -> toySaid(device, about) }
    toys.onNear = { device ->
        toyContacts.remove(device)  // a new link: the toy gets the list again
        devices.firstOrNull { it.id == device }?.let { writeSettings(it) }
    }
    toys.onApplied = { device, rev -> toyApplied(device, rev) }
    toys.onBattery = { device, level -> toyBattery(device, level) }
    toys.onPress = { device, part, gesture -> toyPressed(device, part, gesture) }
    toys.onSignal = { device, to -> toySignal(device, to) }
}

/** The values the server keeps, written to the toy when it is near. */
fun AppModel.writeSettings(device: Device) {
    if (!device.throughPhone || device.rev == null) return
    // Values the server doesn't have yet are not this `rev`: they go to the toy once saved.
    if (!unsaved.has(device.id)) toys.send(device.settingsMessage(), device.id)
    writeContacts(device)
}

/**
 * A sending toy with a screen or a cycling button gets the people its book
 * shows, as the server would give them to a board: only when the list
 * changed. 40 at most, short labels: a message is 4 KB.
 */
fun AppModel.writeContacts(device: Device) {
    if (!device.throughPhone || !device.sends || device.id !in toys.near) return
    if (device.about?.parts?.none { it.needsContacts } != false) return
    writeToyContacts(device.id, device.people(contacts), toyContacts) { toys.send(it, device.id) }
}

internal fun writeToyContacts(id: String, people: List<Contact>, cache: MutableMap<String, String>, send: (JsonObject) -> Boolean) {
    val rows = mutableListOf<JsonObject>()
    fun message() = buildJsonObject {
        put("type", "contacts")
        put("contacts", JsonArray(rows))
    }
    var bytes = message().toString().toByteArray().size
    // Stable ordering keeps the owner's order within both groups.
    for (person in people.sortedByDescending { it.isClose }.take(40)) {
        val row = buildJsonObject {
            put("id", person.id)
            val end = person.label.offsetByCodePoints(0, minOf(24, person.label.codePointCount(0, person.label.length)))
            put("label", person.label.substring(0, end))
            put("close", person.isClose)
            put("rgb", Catalog.hex(Palette.index(person.color)))
        }
        bytes += row.toString().toByteArray().size + if (rows.isEmpty()) 0 else 1 // comma
        if (bytes > ToyFrames.MAX_MESSAGE) break
        rows += row
    }
    val message = message()
    val text = message.toString()
    if (cache[id] != text && send(message)) cache[id] = text
}

/** The book or the people changed: the toys near get the new list. */
fun AppModel.writeContactsToToys() {
    for (device in devices) if (device.throughPhone) writeContacts(device)
}

/**
 * «Отключить»: a toy near forgets the account and keeps its keys, and so
 * does the phone; one away is to be reset, and the phone forgets its own
 * half where Android lets the app. What it means and what is left to do
 * by hand is said in `toyGone`.
 */
fun AppModel.forgetDevice(device: Device) {
    rememberWifi(device.id, null)
    if (!device.throughPhone) return
    val mine = toys.isMine(device.id)
    val forgot = toys.forget(device.id)
    keep("toyAbout", device.id, null)
    toyContacts.remove(device.id)
    if (mine) toyGone = AppModel.ToyGone(device.name, forgot.heard, forgot.unpaired)
}

/**
 * A heart came while the app is open: it writes the event to its toys
 * itself. The phone's pause and quiet hours hold for its toys.
 */
fun AppModel.heartForToys() {
    if (demo != null || !receiveHere || isPaused || isQuiet) return
    val now = System.currentTimeMillis()
    if (now - lastToyHeart <= 2000) return
    lastToyHeart = now
    // Written at once to the toys near; one whose link is down right now is tried for a few seconds.
    toys.heart(devices.filter { it.throughPhone && it.receives }.map { it.id }, wait = 5000) {}
}

/**
 * A heart came with the app closed (Push.kt): the server sends none in the
 * phone's pause and quiet hours, so this one is for the toys too. Those
 * not linked right now are tried for `wait`; `done` once nothing is left.
 */
fun AppModel.heartForToysBehind(wait: Long, done: () -> Unit) {
    val now = System.currentTimeMillis()
    // The same heart may have come over the socket a moment ago, with the app still in front.
    if (demo != null || !signedIn || !receiveHere || now - lastToyHeart <= 2000) {
        done()
        return
    }
    lastToyHeart = now
    // Without the list (never loaded on this phone), every toy of its own: a toy keeps to its switches itself.
    val takers = if (devicesLoaded) devices.filter { it.throughPhone && it.receives }.map { it.id } else null
    toys.heart(takers, wait, done)
}

private fun AppModel.keepToyAbout(id: String, about: JsonObject) = keep("toyAbout", id, canonical(about))

/** The same JSON with its keys in order: two tellings of one `about` read the same. */
private fun canonical(element: JsonElement): String = when (element) {
    is JsonObject -> element.entries.sortedBy { it.key }.joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + canonical(it.value) }
    is JsonArray -> element.joinToString(",", "[", "]") { canonical(it) }
    else -> element.toString()
}

/** The toy says what it is made of at every connect; the server hears it only when it changed (a new firmware). */
private fun AppModel.toySaid(id: String, about: JsonObject) {
    if (demo != null || !signedIn) return
    if (canonical(about) == kept("toyAbout")[id]) return
    scope.launch {
        val mark = unsaved.mark()
        val settings = runCatching { api.putToyAbout(id, about) }.getOrNull() ?: return@launch
        if (unsaved.isOver(mark)) return@launch
        keepToyAbout(id, about)
        // A change saved or made meanwhile is newer than this answer, and goes to the toy itself.
        if (settings.isNotEmpty() && !unsaved.isStale(id, mark) && !unsaved.has(id)) toys.send(settings, id)
        loadDevices()
    }
}

private fun AppModel.toyApplied(id: String, rev: String) {
    val device = devices.firstOrNull { it.id == id } ?: return
    if (device.applied == rev) return
    // With a change not saved yet, it has only what was before it.
    devices = devices.map { if (it.id == id) it.copy(applied = rev.takeIf { !unsaved.has(id) }) else it }
    if (demo != null) return
    scope.launch { runCatching { api.postToyState(id, rev, device.battery) } }
}

/** The battery, when it changed noticeably. */
private fun AppModel.toyBattery(id: String, level: Int) {
    val device = devices.firstOrNull { it.id == id } ?: return
    device.battery?.let { if (kotlin.math.abs(it - level) < 5) return }
    devices = devices.map { if (it.id == id) it.copy(battery = level) else it }
    if (demo != null) return
    scope.launch { runCatching { api.postToyState(id, null, level) } }
}

/**
 * Forward the toy’s signal and return the status to the board.
 */
private fun AppModel.toySignal(id: String, to: JsonElement) {
    if (demo != null || !signedIn) return
    val device = devices.firstOrNull { it.id == id } ?: return
    if (!device.sends) {
        toys.send(buildJsonObject { put("type", "sent"); put("code", 403) }, id)
        return
    }
    scope.launch {
        val code = try {
            api.signal(to)
            202
        } catch (e: ApiError) {
            if (e is ApiError.Status) e.code else -1
        } catch (e: Exception) {
            -1
        }
        toys.send(buildJsonObject { put("type", "sent"); put("code", code) }, id)
    }
}

/** A press on the toy: the app sends as the button is set. */
private fun AppModel.toyPressed(id: String, part: String, gesture: String) {
    if (demo != null || !signedIn) return
    val device = devices.firstOrNull { it.id == id } ?: return
    device.toyPressed(part, gesture) { to -> scope.launch { runCatching { api.signal(to) } } }
}

internal fun Device.toyPressed(part: String, gesture: String, send: (JsonElement) -> Unit) {
    if (!sends) return
    ButtonTarget.of(values?.get(part)?.get(gesture)).pressSignal?.let(send)
}
