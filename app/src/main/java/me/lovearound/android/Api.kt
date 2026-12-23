package me.lovearound.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.time.ZoneId
import java.util.UUID

/** needed-server's REST API (server repo, docs/schema.md), with a Firebase ID token. */
class Api(private val auth: Auth) {
    /**
     * Told of every 403 email_not_verified (the account's address isn't
     * confirmed, and the server asks for it), on the thread of the call.
     */
    @Volatile var onNotVerified: (() -> Unit)? = null

    suspend fun me(): Me = json.decodeFromString(request("GET", "v1/me"))

    suspend fun contacts(): List<Contact> {
        @Serializable data class ListOf(val contacts: List<Contact>)
        return json.decodeFromString<ListOf>(request("GET", "v1/contacts")).contacts
    }

    /** Answers the same whether or not the code belongs to anyone. */
    /** A repeat that finds it already added reads the list and takes it from there. */
    suspend fun addContact(code: String, label: String, close: Boolean, color: Int): Contact = try {
        json.decodeFromString(request("POST", "v1/contacts", buildJsonObject {
            put("code", code); put("label", label); put("close", close); put("color", color)
        }, creates = true))
    } catch (e: ApiError.Done) {
        contacts().lastOrNull { it.inviteUrl?.endsWith("/$code") == true || it.label == label }
            ?: throw ApiError.Status(404, "")
    }

    suspend fun updateContact(id: String, label: String? = null, position: Int? = null, close: Boolean? = null, color: Int? = null) {
        request("PATCH", "v1/contacts/$id", buildJsonObject {
            label?.let { put("label", it) }
            position?.let { put("position", it) }
            close?.let { put("close", it) }
            color?.let { put("color", it) }
        })
    }

    suspend fun deleteContact(id: String) { request("DELETE", "v1/contacts/$id") }

    suspend fun signal(contactId: String) {
        request("POST", "v1/events", buildJsonObject {
            put("type", "signal")
            put("to", buildJsonObject { put("contact", contactId) })
        }, creates = true)
    }

    /** 202 even with nobody online to take it; 429 if one already went this hour. */
    suspend fun signalAnyone() {
        request("POST", "v1/events", buildJsonObject {
            put("type", "signal")
            put("to", buildJsonObject { put("anyone", true) })
        }, creates = true)
    }

    suspend fun devices(): List<Device> {
        @Serializable data class ListOf(val devices: List<Device>)
        return json.decodeFromString<ListOf>(request("GET", "v1/devices")).devices
    }

    /** The token comes back only here, once. */
    suspend fun addDevice(name: String, capabilities: List<String>): Pair<Device, String> {
        @Serializable data class Created(val device: Device, val token: String)
        val created = json.decodeFromString<Created>(request("POST", "v1/devices", buildJsonObject {
            put("name", name); put("kind", "custom")
            put("capabilities", JsonArray(capabilities.map { JsonPrimitive(it) }))
        }, creates = true))
        return created.device to created.token
    }

    /**
     * A board set up over Bluetooth, once it has joined Wi-Fi: its token
     * goes to it over Bluetooth and is never shown.
     */
    suspend fun addBluetoothBoard(name: String, capabilities: List<String>): Pair<Device, String> {
        @Serializable data class Created(val device: Device, val token: String)
        val created = json.decodeFromString<Created>(request("POST", "v1/devices", buildJsonObject {
            put("name", name); put("setup", "bluetooth")
            put("capabilities", JsonArray(capabilities.map { JsonPrimitive(it) }))
            put("tz", ZoneId.systemDefault().id)
        }, creates = true))
        return created.device to created.token
    }

    /** A Bluetooth-only toy: no token, this phone talks to the server for it. */
    suspend fun addToy(name: String, capabilities: List<String>): Device {
        @Serializable data class Created(val device: Device)
        return json.decodeFromString<Created>(request("POST", "v1/devices", buildJsonObject {
            put("name", name); put("setup", "bluetooth"); put("link", "phone")
            put("capabilities", JsonArray(capabilities.map { JsonPrimitive(it) }))
            put("tz", ZoneId.systemDefault().id)
        }, creates = true)).device
    }

    /**
     * Merged into what was set before; `null` is back to the default. The
     * device as it is after. At most 10 a minute per device (429 too_many).
     */
    suspend fun setDeviceValues(id: String, values: PartValues): Device =
        json.decodeFromString(request("PATCH", "v1/devices/$id/settings", buildJsonObject {
            put("values", JsonObject(values.mapValues { JsonObject(it.value) }))
        }))

    /** «Пробное сердечко»: a heart on that one device, as it is set now. 409 "offline" without an open socket of it. */
    suspend fun previewDevice(id: String) { request("POST", "v1/devices/$id/preview") }

    /** For a toy this phone talks for: what it is made of → its `settings` message, to write to it. */
    suspend fun putToyAbout(id: String, about: JsonObject): JsonObject {
        val text = request("PUT", "v1/devices/$id/about", about)
        return try { json.parseToJsonElement(text).jsonObject } catch (e: Exception) { JsonObject(emptyMap()) }
    }

    /** For the same toy: the revision it applied, its battery. */
    suspend fun postToyState(id: String, rev: String?, battery: Int?) {
        if (rev == null && battery == null) return
        request("POST", "v1/devices/$id/state", buildJsonObject {
            rev?.let { put("rev", it) }
            battery?.let { put("battery", it) }
        })
    }

    /** A toy's button: the target is a signal's `to`, pasted as it is. */
    suspend fun signal(to: JsonElement) {
        request("POST", "v1/events", buildJsonObject { put("type", "signal"); put("to", to) }, creates = true)
    }

    suspend fun deleteDevice(id: String) { request("DELETE", "v1/devices/$id") }

    suspend fun updateDevice(id: String, change: JsonObject): Device =
        json.decodeFromString(request("PATCH", "v1/devices/$id", change))

    /** A board's new token, shown only now; the old one stops working at once. */
    suspend fun newDeviceToken(id: String): String {
        @Serializable data class Issued(val token: String)
        return json.decodeFromString<Issued>(request("POST", "v1/devices/$id/token")).token
    }

    /** The card for six digits a device shows; 404 for a wrong or old code. */
    suspend fun findPairing(code: String): PairingCard =
        json.decodeFromString(request("POST", "v1/pairing/find", buildJsonObject { put("code", code) }))

    suspend fun confirmPairing(code: String) {
        request("POST", "v1/pairing/confirm", buildJsonObject { put("code", code) })
    }

    /**
     * This phone as a device of the account (kind android): no token, it
     * signs in as the person. Its settings follow in a PATCH.
     */
    suspend fun addPhone(name: String): Device {
        @Serializable data class Created(val device: Device)
        return json.decodeFromString<Created>(request("POST", "v1/devices", buildJsonObject {
            put("kind", "android"); put("name", name)
            put("capabilities", JsonArray(listOf(JsonPrimitive("receive"))))
        }, creates = true)).device
    }

    /**
     * Where the phone device's notifications go: Firebase Cloud Messaging's
     * address of the app on this phone. 404 once the device was removed.
     */
    suspend fun putDevicePush(id: String, token: String) {
        request("PUT", "v1/devices/$id/push", buildJsonObject { put("token", token); put("sandbox", false) })
    }

    suspend fun deleteMe() { request("DELETE", "v1/me") }

    /**
     * `creates`: a POST that makes something (a device, a person, a heart).
     * It carries an `Idempotency-Key`, the same on every try of this call,
     * and is tried once more when the connection broke under it: OkHttp
     * repeats a request on a pooled connection that turns out dead, but not
     * every such case (a timeout once the request went, a route it has
     * already failed on). With the key the server makes it once however
     * many tries reached it (lovearound-me/ios#3); a server that doesn't
     * know the header ignores it. A repeat of a new device gets that device
     * with a new token; of a contact, 409 `idempotency_repeat` ([ApiError.Done]);
     * one that came while the first still runs waits for it here.
     */
    private suspend fun request(method: String, path: String, body: JsonElement? = null, creates: Boolean = false): String = withContext(Dispatchers.IO) {
        val key = if (creates) UUID.randomUUID().toString() else null
        var refreshed = false
        var retried = false
        var waited = 0
        while (true) {
            val token = auth.token(forceRefresh = refreshed)
            val builder = Request.Builder()
                .url(Config.API_BASE + path)
                .header("Authorization", "Bearer $token")
                .header("X-Client", Config.client)
            key?.let { builder.header("Idempotency-Key", it) }
            val payload = body?.toString()?.toRequestBody("application/json".toMediaType())
            builder.method(method, payload ?: if (method == "POST" || method == "PUT" || method == "PATCH") ByteArray(0).toRequestBody() else null)
            val response = try {
                http.newCall(builder.build()).execute()
            } catch (e: IOException) {
                if (key != null && !retried && Retry.worthIt(e)) {
                    retried = true
                    delay(Retry.PAUSE_MS)
                    continue
                }
                throw ApiError.Network
            }
            response.use {
                val text = it.body?.string() ?: ""
                // Once more with a fresh token. Refused again, it stays a 401 and
                // the session is kept: the fault is on the server's side.
                if (it.code == 401 && !refreshed) {
                    refreshed = true
                    return@use
                }
                if (it.code !in 200..299) {
                    // `error` is for people and may change; `code` is for programs.
                    val said = try { json.parseToJsonElement(text).jsonObject } catch (e: Exception) { null }
                    val reason = said?.get("code").asText ?: ""
                    // Our repeat came while the first with this key still runs on the
                    // server: wait as it says and ask again, a few times.
                    if (it.code == 409 && reason == "idempotency_in_flight" && waited < 3) {
                        waited++
                        delay((retryAfterOf(said, it.header("Retry-After")) ?: 1).coerceIn(1, 5) * 1000L)
                        return@use
                    }
                    if (it.code == 409 && reason == "idempotency_repeat") {
                        // An event needs no answer: done is done.
                        if (path == "v1/events") return@withContext ""
                        throw ApiError.Done
                    }
                    val error = ApiError.Status(it.code, said?.get("error").asText ?: "", said?.get("code").asText ?: "",
                        if (it.code == 429) retryAfterOf(said, it.header("Retry-After")) else null)
                    if (error.notVerified) onNotVerified?.invoke()
                    throw error
                }
                return@withContext text
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException()
    }

    /** When a creating POST is tried again. */
    object Retry {
        const val PAUSE_MS = 300L

        /**
         * The connection broke (reset, closed, timed out), not a phone
         * without any network (no host found, no route) or a call that was
         * called off: there is nothing to repeat then.
         */
        fun worthIt(e: IOException): Boolean =
            e !is UnknownHostException && e !is NoRouteToHostException && e.message != "Canceled"
    }
}
