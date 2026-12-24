package me.lovearound.android

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** A person in the address book, as the server gives it to a device. */
@Serializable
data class Contact(
    /** The server's id for this entry; the person's own id never leaves it. */
    val id: String,
    val label: String,
    val position: Int = 0,
    /** A close person: a circle first. Older servers leave it out. */
    val close: Boolean? = null,
    /** The owner's color for them, an index into `Palette`. */
    val color: Int? = null,
    /** The person's Love ID link, as it was added. */
    @SerialName("invite_url") val inviteUrl: String? = null,
) {
    val isClose: Boolean get() = close ?: false
}

/** One of the person's own devices: a phone, a computer, Telegram, a watch, a lamp, a board. */
@Serializable
data class Device(
    val id: String,
    val kind: String? = null,
    val name: String,
    val capabilities: List<String> = emptyList(),
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    /** What a device paired by code asked for: the most it may do. */
    @SerialName("requested_capabilities") val requestedCapabilities: List<String>? = null,
    @SerialName("accept_anyone") val acceptAnyone: Boolean? = null,
    @SerialName("quiet_hours") val quietHours: QuietHours? = null,
    // Device protocol v1 (server's docs/schema.md, "What a device is made of").
    /** How it joined: app | code | bluetooth. */
    val setup: String? = null,
    /** "phone": a Bluetooth-only toy a phone talks for; else the server does. */
    val link: String? = null,
    val tz: String? = null,
    val book: DeviceBook? = null,
    /** A socket of it is open now; none for a toy a phone talks for. */
    val online: Boolean? = null,
    val about: DeviceAbout? = null,
    /** What the owner wants, as a revision, and the last one the device applied. */
    val rev: String? = null,
    val values: PartValues? = null,
    val applied: String? = null,
    val battery: Int? = null,
    /** A phone's pause, RFC 3339; only the phone itself changes it. */
    @SerialName("paused_until") val pausedUntil: String? = null,
    /** Telegram: receiving is off because the person blocked the bot. */
    val blocked: Boolean? = null,
) {
    val receives: Boolean get() = "receive" in capabilities
    val sends: Boolean get() = "send" in capabilities
    val paired: Boolean get() = requestedCapabilities != null
    fun may(capability: String): Boolean = requestedCapabilities?.contains(capability) ?: true
}

/**
 * A daily window with no hearts at all, in the time zone of the phone that
 * set it. Nothing is held for later.
 */
@Serializable
data class QuietHours(val from: String, val to: String, val tz: String) {
    /** Whether `instant` falls in the window, `from` inclusive: as the server's quiet.rs. */
    fun contains(instant: Instant = Instant.now()): Boolean {
        val from = minutes(from) ?: return false
        val to = minutes(to) ?: return false
        if (from == to) return false
        val zone = try { ZoneId.of(tz) } catch (e: Exception) { ZoneId.systemDefault() }
        val local = ZonedDateTime.ofInstant(instant, zone)
        val now = local.hour * 60 + local.minute
        return if (from < to) now in from until to else (now >= from || now < to)
    }

    companion object {
        fun minutes(hhmm: String): Int? {
            val parts = hhmm.split(":").mapNotNull { it.toIntOrNull() }
            if (parts.size != 2 || parts[0] !in 0..23 || parts[1] !in 0..59) return null
            return parts[0] * 60 + parts[1]
        }
    }
}

@Serializable
data class Me(val uid: String, @SerialName("invite_url") val inviteUrl: String)

/** What a device showing a code asked for (POST /v1/pairing/find). */
@Serializable
data class PairingCard(val name: String, val kind: String? = null, val capabilities: List<String> = emptyList())

/** A device's values: by part id, then by setting. */
typealias PartValues = Map<String, Map<String, JsonElement>>

// A setting's value is a number, a string, a switch, or an object (a
// button's target, a night light): read leniently, whatever came.
val JsonElement?.asBool: Boolean? get() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
val JsonElement?.asInt: Int?
    get() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.let { it.intOrNull ?: it.doubleOrNull?.let { d -> Math.round(d).toInt() } }
val JsonElement?.asText: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
fun JsonElement?.at(key: String): JsonElement? = (this as? JsonObject)?.get(key)?.takeIf { it !is JsonNull }
private fun JsonElement?.texts(): List<String>? = (this as? JsonArray)?.mapNotNull { it.asText }

/**
 * Whom a device's own list of people shows: everyone, the close ones, or
 * the ones picked. Only a filter of what it sees.
 */
@Serializable(with = DeviceBookSerializer::class)
sealed class DeviceBook {
    data object All : DeviceBook()
    data object Close : DeviceBook()
    data class Chosen(val ids: List<String>) : DeviceBook()

    fun toJson(): JsonElement = when (this) {
        All -> JsonPrimitive("all")
        Close -> JsonPrimitive("close")
        is Chosen -> JsonArray(ids.map { JsonPrimitive(it) })
    }

    companion object {
        fun from(element: JsonElement): DeviceBook =
            element.texts()?.let { Chosen(it) } ?: if (element.asText == "close") Close else All
    }
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object DeviceBookSerializer : KSerializer<DeviceBook> {
    override val descriptor = SerialDescriptor("me.lovearound.DeviceBook", JsonElement.serializer().descriptor)
    override fun deserialize(decoder: Decoder): DeviceBook = DeviceBook.from((decoder as JsonDecoder).decodeJsonElement())
    override fun serialize(encoder: Encoder, value: DeviceBook) = (encoder as JsonEncoder).encodeJsonElement(value.toJson())
}

/** One part of a device: a ring of LEDs, a buzzer, a button. */
data class DevicePart(
    /** Unique in the device; the kind itself when the firmware gave none. */
    val id: String,
    val kind: String,
    /** The settings this part really has, of its kind's. */
    val settings: List<String> = emptyList(),
    /** The device's own lists for `effect` and `melody`. */
    val effects: List<String>? = null,
    val melodies: List<String>? = null,
    val leds: Int? = null,
    val targets: List<String>? = null,
    /** What it says of its effects (`effect_info`): by the effect's word. */
    val effectInfo: Map<String, EffectInfo> = emptyMap(),
) {
    fun has(setting: String): Boolean = setting in settings
}

/** Of one effect: what the device calls it, and whether it shows the color picked. */
data class EffectInfo(val name: String? = null, val color: Boolean = true)

/** What a device is made of, as it said itself. */
@Serializable(with = DeviceAboutSerializer::class)
data class DeviceAbout(
    val proto: Int = 1,
    val model: String? = null,
    val firmware: String? = null,
    /** What it asks to do, read once at setup: receive and/or send. */
    val wants: List<String>? = null,
    /** How it can talk to the server: "server" (its own Wi-Fi), "phone" (through a phone), or both, and then the person picks. */
    val links: List<String>? = null,
    val parts: List<DevicePart> = emptyList(),
) {
    /** «heart-ring 2.1.0», or nothing. */
    val modelLine: String get() = listOfNotNull(model, firmware).filter { it.isNotEmpty() }.joinToString(" ")

    fun toJson(): JsonObject = buildJsonObject {
        put("proto", proto)
        model?.let { put("model", it) }
        firmware?.let { put("firmware", it) }
        wants?.let { put("wants", JsonArray(it.map { w -> JsonPrimitive(w) })) }
        links?.let { put("links", JsonArray(it.map { l -> JsonPrimitive(l) })) }
        put("parts", JsonArray(parts.map { part ->
            buildJsonObject {
                put("id", part.id)
                put("kind", part.kind)
                put("settings", JsonArray(part.settings.map { s -> JsonPrimitive(s) }))
                part.effects?.let { put("effects", JsonArray(it.map { e -> JsonPrimitive(e) })) }
                if (part.effectInfo.isNotEmpty()) put("effect_info", JsonObject(part.effectInfo.mapValues { (_, info) ->
                    buildJsonObject {
                        info.name?.let { put("name", it) }
                        if (!info.color) put("color", false)
                    }
                }))
                part.melodies?.let { put("melodies", JsonArray(it.map { m -> JsonPrimitive(m) })) }
                part.targets?.let { put("targets", JsonArray(it.map { t -> JsonPrimitive(t) })) }
                part.leds?.let { put("leds", it) }
            }
        }))
    }

    companion object {
        /** Lenient: a part that doesn't read is skipped, not the whole device. */
        fun from(element: JsonElement): DeviceAbout {
            val fields = element as? JsonObject ?: return DeviceAbout()
            val parts = (fields["parts"] as? JsonArray).orEmpty().mapNotNull { part ->
                val kind = part.at("kind").asText ?: return@mapNotNull null
                DevicePart(part.at("id").asText ?: kind, kind, part.at("settings").texts() ?: emptyList(),
                    part.at("effects").texts(), part.at("melodies").texts(), part.at("leds").asInt, part.at("targets").texts(),
                    (part.at("effect_info") as? JsonObject).orEmpty().mapValues { (_, info) ->
                        EffectInfo(info.at("name").asText?.trim()?.takeIf { it.isNotEmpty() }, info.at("color").asBool ?: true)
                    })
            }
            return DeviceAbout(fields["proto"].asInt ?: 1, fields["model"].asText, fields["firmware"].asText,
                fields["wants"].texts(), fields["links"].texts(), parts)
        }
    }
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object DeviceAboutSerializer : KSerializer<DeviceAbout> {
    override val descriptor = SerialDescriptor("me.lovearound.DeviceAbout", JsonElement.serializer().descriptor)
    override fun deserialize(decoder: Decoder): DeviceAbout = DeviceAbout.from((decoder as JsonDecoder).decodeJsonElement())
    override fun serialize(encoder: Encoder, value: DeviceAbout) = (encoder as JsonEncoder).encodeJsonElement(value.toJson())
}
