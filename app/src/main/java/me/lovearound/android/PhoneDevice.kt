package me.lovearound.android

import kotlinx.serialization.Serializable
import java.time.Instant

/*
 * This phone as a device of the account (server docs/superpowers/specs/
 * 2026-12-10-apps-as-devices-design.md, part B): it makes its own device,
 * and «Получать сердечки», «от кого угодно», quiet hours and the pause live
 * on it, so any app can change them. The local copy is what shows before the
 * list comes, and what works while there is no device.
 */

/** The device this phone made, remembered for the account that made it. */
@Serializable
data class OwnDevice(val uid: String, val id: String) {
    companion object {
        fun encode(uid: String, id: String): String = json.encodeToString(serializer(), OwnDevice(uid, id))

        /** The remembered id, if it belongs to the account signed in now. */
        fun idFor(stored: String?, uid: String?): String? {
            if (stored == null || uid == null) return null
            val own = try { json.decodeFromString(serializer(), stored) } catch (e: Exception) { return null }
            return own.id.takeIf { own.uid == uid && it.isNotEmpty() }
        }
    }
}

/** The phone's name as its owner set it (`Settings.Global.DEVICE_NAME`), else the model. */
fun phoneName(deviceName: String?, model: String): String =
    (deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: model.trim().takeIf { it.isNotEmpty() } ?: "Android").take(64)

/** The four settings of this phone kept on its device. */
data class PhoneSettings(val receive: Boolean, val anyone: Boolean, val quietHours: QuietHours?, val pausedUntil: Instant?) {
    /** All four at once: carried over when the device is made. A pause already over is none. */
    fun change(now: Instant = Instant.now()): DeviceChange = DeviceChange(
        capabilities = if (receive) listOf("receive") else emptyList(),
        acceptAnyone = anyone,
        setsQuietHours = true, quietHours = quietHours,
        setsPause = true, pausedUntil = pausedUntil?.takeIf { it.isAfter(now) },
    )

    companion object {
        /** As the device's entry says; what it leaves out stays as `local` has it. */
        fun of(device: Device, local: PhoneSettings, now: Instant = Instant.now()) = PhoneSettings(
            receive = device.receives,
            anyone = device.acceptAnyone ?: local.anyone,
            quietHours = device.quietHours,
            pausedUntil = pausedTill(device, now),
        )
    }
}
