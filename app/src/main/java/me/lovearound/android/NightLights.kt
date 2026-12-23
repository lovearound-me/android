package me.lovearound.android

import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The color and the brightness each night light had when it was switched off
 * here, to come back with them: «off» on the server keeps neither.
 */
class NightLights(private val prefs: SharedPreferences) {
    fun last(device: String, part: String): JsonObject? = saved()[key(device, part)] as? JsonObject

    fun remember(device: String, part: String, light: JsonObject) = save(saved() + (key(device, part) to light))

    /** The server's list came (never after a failure to get it): what isn't in it any more is forgotten. */
    fun loaded(devices: List<Device>) {
        val all = saved()
        val kept = all.filterKeys { key -> devices.any { key.startsWith(key(it.id, "")) } }
        if (kept.size != all.size) save(kept)
    }

    /** Signed out. */
    fun clear() = save(emptyMap())

    private fun key(device: String, part: String) = "$device/$part"

    private fun saved(): Map<String, JsonElement> =
        prefs.getString(SAVED, null)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: emptyMap()

    private fun save(all: Map<String, JsonElement>) =
        prefs.edit().apply { if (all.isEmpty()) remove(SAVED) else putString(SAVED, JsonObject(all).toString()) }.apply()

    private companion object { const val SAVED = "nightLights" }
}
