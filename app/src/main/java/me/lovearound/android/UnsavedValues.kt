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

    /** Counts the saves the server refused. */
    private val refusals = mutableMapOf<String, Int>()

    /** Counts the sign-outs: an answer asked for before one is nobody's. */
    private var session = 0

    /** What an answer can know of: taken before asking the server. */
    data class Mark(val session: Int, val saves: Map<String, Int>)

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

    /** The card was changed on the server otherwise (its name, what it may do): an answer asked for before is older. */
    fun edited(id: String) {
        saves[id] = (saves[id] ?: 0) + 1
    }

    /** The server said no: the values are forgotten. */
    fun refused(id: String) {
        if (sending.remove(id) != null) refusals[id] = refusals(id) + 1
    }

    fun refusals(id: String) = refusals[id] ?: 0

    /** To be sent again, with anything newer on top. */
    fun retry(id: String) {
        val again = sending.remove(id) ?: return
        waiting[id] = again.over(waiting[id] ?: emptyMap())
    }

    /** The device is removed: its changes go with it, and a list asked for before has it still. */
    fun forget(id: String) {
        waiting.remove(id)
        sending.remove(id)
        saves[id] = (saves[id] ?: 0) + 1
    }

    fun mark() = Mark(session, saves.toMap())

    /** Whether the person signed out since. */
    fun isOver(mark: Mark) = mark.session != session

    /** Whether an answer about this device, asked for at `mark`, may be older than a save. */
    fun isStale(id: String, mark: Mark) = saves[id] != mark.saves[id]

    /**
     * An answer no save came in the middle of: one that may be older is asked
     * for again, never mixed with what is on the screen. Null: the person
     * signed out, or saves kept coming.
     */
    suspend fun <T> upToDate(ask: suspend () -> T): T? {
        repeat(3) {
            val asked = mark()
            val answer = ask()
            if (isOver(asked)) return null
            if (mark() == asked) return answer
        }
        return null
    }

    /**
     * The server's `answer` with what was changed here since: no device has that
     * yet, and the server gave it no `rev`. Without one the values go to no toy.
     */
    fun settled(answer: Device): Device =
        if (has(answer.id)) onTop(onTop(answer, sending[answer.id]), waiting[answer.id]).copy(rev = null, applied = null) else answer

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
        refusals.clear()
        session += 1
    }

    private fun PartValues.over(newer: PartValues): PartValues =
        this + newer.mapValues { (part, settings) -> (this[part] ?: emptyMap()) + settings }
}

/** The settings, and how far the device is with them, as `other` has them. */
internal fun Device.valuesOf(other: Device) = copy(values = other.values, rev = other.rev, applied = other.applied)
