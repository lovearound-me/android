package me.lovearound.android

import kotlinx.serialization.json.JsonElement

/**
 * Settings of devices changed here that the server's answers may not have yet:
 * what waits to be sent, and what is on its way. An answer read before a save
 * must not undo it on the screen. The iPhone app's UnsavedValues.swift.
 */
internal class UnsavedValues {
    private val waiting = mutableMapOf<String, PartValues>()
    private val sending = mutableMapOf<String, PartValues>()

    /** Counts the saves the server took: an answer asked for before one may be older than it. */
    private val saves = mutableMapOf<String, Int>()

    fun change(id: String, part: String, setting: String, value: JsonElement) {
        waiting[id] = (waiting[id] ?: emptyMap()).over(mapOf(part to mapOf(setting to value)))
    }

    fun isSending(id: String) = id in sending

    fun has(id: String) = id in waiting || id in sending

    /** What to send now; null: nothing, or a request is on its way. */
    fun take(id: String): PartValues? {
        if (isSending(id)) return null
        return waiting.remove(id)?.also { sending[id] = it }
    }

    fun saved(id: String) {
        if (sending.remove(id) != null) saves[id] = (saves[id] ?: 0) + 1
    }

    /** The server said no: the values are forgotten. */
    fun refused(id: String) {
        sending.remove(id)
    }

    /** To be sent again, with anything newer on top. */
    fun retry(id: String) {
        val again = sending.remove(id) ?: return
        waiting[id] = again.over(waiting[id] ?: emptyMap())
    }

    /** Taken before asking the server, for `settled`. */
    fun mark(): Map<String, Int> = saves.toMap()

    /** `answer`, asked for at `mark`, with what was changed here since; `shown` is the device as it is now. */
    fun settled(answer: Device, shown: Device?, mark: Map<String, Int>): Device {
        val base = if (shown != null && saves[answer.id] != mark[answer.id]) answer.valuesOf(shown) else answer
        return onTop(onTop(base, sending[answer.id]), waiting[answer.id])
    }

    private fun onTop(device: Device, values: PartValues?): Device {
        var out = device
        for ((part, settings) in values ?: emptyMap()) {
            for ((setting, value) in settings) out = out.with(part, setting, value)
        }
        return out
    }

    fun clear() {
        waiting.clear()
        sending.clear()
        saves.clear()
    }

    private fun PartValues.over(newer: PartValues): PartValues =
        this + newer.mapValues { (part, settings) -> (this[part] ?: emptyMap()) + settings }
}

/** The settings, and how far the device is with them, as `other` has them. */
internal fun Device.valuesOf(other: Device) = copy(values = other.values, rev = other.rev, applied = other.applied)
