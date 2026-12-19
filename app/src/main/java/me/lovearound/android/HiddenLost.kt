package me.lovearound.android

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant

/**
 * Devices whose «Нет связи с …» was put away by hand, each with when it was
 * last in touch: back in touch and lost again, it is another time, and the
 * hint is shown again. Kept on this phone.
 */
class HiddenLost(private val prefs: SharedPreferences) {
    /** By the device's id, the moment in milliseconds: the server may write the same one in different ways. */
    private var hidden by mutableStateOf(saved())

    /** Those of the lost whose hint wasn't put away. */
    fun shown(lost: List<Device>): List<Device> = lost.filter { seen(it) == null || hidden[it.id] != seen(it) }

    fun hide(lost: List<Device>) = set(hidden + lost.mapNotNull { device -> seen(device)?.let { device.id to it } })

    /** The server's list came (never after a failure to get it): who isn't in it any more is forgotten. */
    fun loaded(devices: List<Device>) {
        val ids = devices.map { it.id }.toSet()
        if (!ids.containsAll(hidden.keys)) set(hidden.filterKeys { it in ids })
    }

    /** Signed out. */
    fun clear() = set(emptyMap())

    private fun seen(device: Device): Long? =
        device.lastSeenAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    private fun set(all: Map<String, Long>) {
        hidden = all
        prefs.edit().putStringSet(SAVED, all.map { (id, seen) -> "$seen $id" }.toSet()).apply()
    }

    private fun saved(): Map<String, Long> = prefs.getStringSet(SAVED, null).orEmpty().mapNotNull { entry ->
        entry.substringBefore(' ').toLongOrNull()?.let { entry.substringAfter(' ', "") to it }
    }.toMap()

    private companion object {
        const val SAVED = "hiddenLost"
    }
}
