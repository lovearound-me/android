package me.lovearound.android

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

// Device protocol v1 (server repo, docs/schema.md, "What a device is made
// of"): a device says what it is made of, its parts; each kind of part has
// standard settings, and the card draws a row per part. Unknown kinds and
// settings are skipped, so a newer firmware works with an older app. The
// iPhone app's DeviceParts.swift.

/** The catalog's kinds of parts. */
enum class PartKind(val raw: String) {
    Light("light"), Sound("sound"), Vibration("vibration"), Motion("motion"), Switch("switch"), Screen("screen"), Button("button");

    val title: String
        get() = when (this) {
            Light -> tr("Свет")
            Sound -> tr("Звук")
            Vibration -> tr("Вибрация")
            Motion -> tr("Движение")
            Switch -> tr("Выключатель")
            Screen -> tr("Экран")
            Button -> tr("Кнопка")
        }

    /** Every kind but a button and a screen can be off, listed or not. */
    val canBeOff: Boolean get() = this != Button && this != Screen

    companion object {
        fun of(kind: String): PartKind? = entries.firstOrNull { it.raw == kind }
    }
}

val DevicePart.cyclesFavorites: Boolean get() = known == PartKind.Button && targets?.contains("favorites") == true
val DevicePart.needsContacts: Boolean get() = known == PartKind.Screen || cyclesFavorites
val DevicePart.known: PartKind? get() = PartKind.of(kind)

/** The parts the card can draw: a kind of the catalog, its id not seen before. */
val DeviceAbout.shownParts: List<DevicePart>
    get() {
        val seen = mutableSetOf<String>()
        return parts.filter { it.known != null && seen.add(it.id) }
    }

/** «Свет», or «Свет · ring2» when the device has two lights. */
fun DeviceAbout.title(part: DevicePart): String {
    val kind = part.known ?: return part.id
    val twins = shownParts.count { it.kind == part.kind } > 1
    return if (twins) kind.title + " · " + part.id else kind.title
}

/** The catalog's names, the platform's defaults, and a part's line on the card. */
object Catalog {
    const val PINK = "#E86A9A"

    fun hex(index: Int): String = String.format(java.util.Locale.ROOT, "#%06X", Palette.all[index].argb and 0xFFFFFF)

    /** A `#RRGGBB` as a color's bits (opaque); null for `random` or anything else. */
    fun argb(hex: String?): Long? {
        if (hex == null || hex.length != 7 || !hex.startsWith("#")) return null
        return hex.drop(1).toLongOrNull(16)?.let { 0xFF000000 or it }
    }

    /** Which of the twelve a `#RRGGBB` is; null for any other. */
    fun index(hex: String?): Int? = Palette.all.indices.firstOrNull { hex(it) == hex?.uppercase() }

    /** «розовый» for one of the twelve, the hex itself for any other. */
    fun colorName(hex: String): String {
        if (hex == "random") return tr("случайный цвет")
        val i = index(hex) ?: return hex
        return lower(Palette.all[i].name)
    }

    /** Names from the catalog are translated; a device's own are as it calls them, else its bare word. */
    fun effect(name: String, part: DevicePart): String = when (name) {
        "glow" -> tr("Вспышка")
        "pulse" -> tr("Пульс")
        "heartbeat" -> tr("Сердцебиение")
        "breathe" -> tr("Дыхание")
        "wave" -> tr("Волна")
        "fill" -> tr("Заливка")
        "sparkle" -> tr("Искры")
        "rainbow" -> tr("Радуга")
        else -> part.effectInfo[name]?.name ?: name
    }

    /** Whether an effect shows the color the person picked. */
    fun usesColor(effect: String, part: DevicePart) = effect != "rainbow" && part.effectInfo[effect]?.color != false

    fun melody(name: String): String = when (name) {
        "short" -> tr("Короткая")
        "two_notes" -> tr("Две ноты")
        "heartbeat" -> tr("Сердцебиение")
        else -> name
    }

    fun pattern(name: String): String = when (name) {
        "one" -> tr("Один раз")
        "two" -> tr("Два раза")
        "heartbeat" -> tr("Сердцебиение")
        else -> name
    }

    fun switchMode(name: String): String = when (name) {
        "on" -> tr("Горит")
        "blink" -> tr("Мигает")
        else -> name
    }

    fun idleView(name: String): String = when (name) {
        "clock" -> tr("Время")
        "heart" -> tr("Сердечко")
        "off" -> tr("Ничего")
        else -> name
    }

    fun sleepAfter(seconds: Int): String = when (seconds) {
        0 -> tr("Никогда")
        10 -> tr("10 секунд")
        60 -> tr("1 минута")
        300 -> tr("5 минут")
        else -> seconds(seconds)
    }

    /** «3 с». */
    fun seconds(n: Int): String = tr("{n} с", "n" to n.toString())

    private fun lower(text: String) = text.lowercase(Strings.locale)

    /**
     * The platform's default where the server gave no value (it always
     * does; this is for a toy's `about` read before the server saw it).
     */
    fun fallback(kind: PartKind, setting: String, part: DevicePart): JsonElement = when {
        setting == "on" -> JsonPrimitive(true)
        kind == PartKind.Light && setting == "color" -> JsonPrimitive(PINK)
        (kind == PartKind.Light || kind == PartKind.Screen) && setting == "brightness" -> JsonPrimitive(60)
        (kind == PartKind.Light || kind == PartKind.Screen) && setting == "effect" ->
            part.effects?.firstOrNull()?.let { JsonPrimitive(it) } ?: JsonNull
        kind == PartKind.Motion && setting == "speed" -> JsonPrimitive(50)
        kind == PartKind.Light && setting == "idle" -> JsonPrimitive("off")
        kind == PartKind.Light && setting == "auto_brightness" -> JsonPrimitive(false)
        kind == PartKind.Sound && setting == "volume" -> JsonPrimitive(50)
        kind == PartKind.Sound && setting == "melody" -> part.melodies?.firstOrNull()?.let { JsonPrimitive(it) } ?: JsonNull
        kind == PartKind.Vibration && setting == "strength" -> JsonPrimitive(60)
        kind == PartKind.Vibration && setting == "pattern" -> JsonPrimitive("heartbeat")
        kind == PartKind.Motion && setting == "times" -> JsonPrimitive(3)
        kind == PartKind.Switch && setting == "mode" -> JsonPrimitive("on")
        kind == PartKind.Switch && setting == "duration" -> JsonPrimitive(10)
        kind == PartKind.Screen && setting == "sleep_after" -> JsonPrimitive(60)
        kind == PartKind.Screen && setting == "idle_view" -> JsonPrimitive("heart")
        kind == PartKind.Screen && setting == "rotate" -> JsonPrimitive(0)
        kind == PartKind.Screen && setting == "lang" -> JsonPrimitive("en")
        kind == PartKind.Button && setting == "confirm" -> JsonPrimitive(true)
        else -> JsonNull
    }

    /** The part's line on the card: «розовый · сердцебиение · 60%». */
    fun summary(part: DevicePart, device: Device, contacts: List<Contact>): String {
        val kind = part.known ?: return ""
        fun value(setting: String) = device.value(part, setting)
        if (kind.canBeOff && value("on").asBool == false) return tr("выключен")
        val bits = mutableListOf<String>()
        when (kind) {
            PartKind.Light -> {
                if (part.has("color") && !(part.has("effect") && value("effect").asText?.let { usesColor(it, part) } == false)) value("color").asText?.let { bits += colorName(it) }
                if (part.has("effect")) value("effect").asText?.let { bits += if (part.effectInfo[it]?.name != null) effect(it, part) else lower(effect(it, part)) }
                if (part.has("brightness")) value("brightness").asInt?.let { bits += "$it%" }
            }
            PartKind.Sound -> {
                if (part.has("melody")) value("melody").asText?.let { bits += lower(melody(it)) }
                if (part.has("volume")) value("volume").asInt?.let { bits += "$it%" }
            }
            PartKind.Vibration -> {
                if (part.has("pattern")) value("pattern").asText?.let { bits += lower(pattern(it)) }
                if (part.has("strength")) value("strength").asInt?.let { bits += "$it%" }
            }
            PartKind.Motion -> {
                if (part.has("times")) value("times").asInt?.let { bits += "×$it" }
                if (part.has("speed")) value("speed").asInt?.let { bits += "$it%" }
            }
            PartKind.Switch -> {
                if (part.has("mode")) value("mode").asText?.let { bits += lower(switchMode(it)) }
                if (part.has("duration")) value("duration").asInt?.let { bits += seconds(it) }
            }
            PartKind.Screen -> {
                if (part.has("idle_view")) value("idle_view").asText?.let { bits += lower(idleView(it)) }
                if (part.has("brightness")) value("brightness").asInt?.let { bits += "$it%" }
            }
            PartKind.Button -> {
                for ((gesture, prefix) in listOf("press" to "", "long_press" to tr("долго: "), "double_press" to tr("дважды: "))) {
                    if (!part.has(gesture)) continue
                    when (val target = ButtonTarget.of(value(gesture))) {
                        ButtonTarget.Favorites -> {
                            val label = tr("Перебирать избранных")
                            bits += prefix + if (Strings.lang == "de") label else lower(label)
                        }
                        ButtonTarget.Anyone -> bits += prefix + tr("кому-нибудь")
                        is ButtonTarget.Person -> bits += prefix + (contacts.firstOrNull { it.id == target.id }?.label ?: tr("человеку"))
                        ButtonTarget.Nothing -> if (gesture == "press") bits += tr("ничего")
                    }
                }
            }
        }
        return if (bits.isEmpty()) tr("включён") else bits.joinToString(" · ")
    }
}

/** A direct recipient, a choice made by the board, or nothing. */
sealed class ButtonTarget {
    data object Nothing : ButtonTarget()
    data object Anyone : ButtonTarget()
    data object Favorites : ButtonTarget()

    // The board chooses a favorite and sends a separate signal after the pause.
    val pressSignal: JsonElement?
        get() = when (this) {
            Favorites, Nothing -> null
            Anyone, is Person -> json
        }

    data class Person(val id: String) : ButtonTarget()

    val json: JsonElement
        get() = when (this) {
            Nothing -> JsonNull
            Favorites -> buildJsonObject { put("favorites", true) }
            Anyone -> buildJsonObject { put("anyone", true) }
            is Person -> buildJsonObject { put("contact", id) }
        }

    companion object {
        fun of(value: JsonElement?): ButtonTarget {
            if (value.at("favorites").asBool == true) return Favorites
            value.at("contact").asText?.let { return Person(it) }
            return if (value.at("anyone").asBool == true) Anyone else Nothing
        }
    }
}

/** Talks to a phone over Bluetooth and has no Wi-Fi: the phone talks to the server for it. */
val Device.throughPhone: Boolean get() = link == "phone"

/** Set up over Bluetooth: can be set up again, keeping its name and values. */
val Device.bluetoothSetup: Boolean get() = setup == "bluetooth"

/** A setting's value: the server's (always complete), else the platform's. */
fun Device.value(part: DevicePart, setting: String): JsonElement {
    values?.get(part.id)?.get(setting)?.let { return it }
    val kind = part.known ?: return JsonNull
    return Catalog.fallback(kind, setting, part)
}

/** What the owner set has reached the device. */
val Device.isApplied: Boolean get() = rev != null && rev == applied

/**
 * Can use the list of people: a device with its own token reads it from the server, whether it
 * sends or not; a toy behind a phone gets it for a screen or a button that cycles favorites.
 */
val Device.listsPeople: Boolean get() = !throughPhone || about?.parts.orEmpty().any { it.needsContacts }

/** The people its own list shows. */
fun Device.people(contacts: List<Contact>): List<Contact> = when (val book = book ?: DeviceBook.All) {
    DeviceBook.All -> contacts
    DeviceBook.Close -> contacts.filter { it.isClose }
    is DeviceBook.Chosen -> contacts.filter { it.id in book.ids }
}

/** With `setting` of `part` set to `value`; `JsonNull` is back to the default. */
fun Device.with(part: String, setting: String, value: JsonElement): Device {
    val all = (values ?: emptyMap()).toMutableMap()
    val its = (all[part] ?: emptyMap()).toMutableMap()
    if (value is JsonNull) its.remove(setting) else its[setting] = value
    all[part] = its
    return copy(values = all)
}

/** The `settings` message, as the server writes it: for a toy this phone talks for. */
fun Device.settingsMessage(now: Instant = Instant.now()): JsonObject {
    val zone = tz?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
    return buildJsonObject {
        put("type", "settings")
        put("rev", rev ?: "")
        put("name", name)
        put("capabilities", JsonArray(capabilities.map { JsonPrimitive(it) }))
        put("tz", zone.id)
        put("utc_offset", zone.rules.getOffset(now).totalSeconds / 60)
        put("now", now.truncatedTo(ChronoUnit.SECONDS).toString())
        put("values", JsonObject((values ?: emptyMap()).mapValues { JsonObject(it.value) }))
    }
}
