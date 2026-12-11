package me.lovearound.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** What the server or the network said no with. */
sealed class ApiError : Exception() {
    /**
     * `reason` is the server's `code`, for programs: "offline", "book_full", "no_about".
     * `retryAfter`: a 429's seconds to wait, if it said.
     */
    data class Status(val code: Int, val error: String, val reason: String = "", override val retryAfter: Int? = null) : ApiError()
    data object Network : ApiError()
    /**
     * 409 `idempotency_repeat`: a repeat with the same `Idempotency-Key`; the first did
     * reach the server, and no answer comes again.
     */
    data object Done : ApiError()

    /**
     * 403 email_not_verified: an account with an email and a password whose
     * address isn't confirmed yet, once the server asks for it (never a 401,
     * which would end the session).
     */
    val notVerified: Boolean
        get() = this is Status && code == 403 && (error == "email_not_verified" || reason == "email_not_verified")

    /** A 13th close person: «Рядом» holds 12. */
    val tooManyClose: Boolean get() = this is Status && code == 409 && reason == "too_many_close"

    val status: Int get() = (this as? Status)?.code ?: 0
    val kind: String get() = (this as? Status)?.reason ?: ""
    open val retryAfter: Int? get() = null

    override val message: String
        get() {
            if (this is Network) return tr("Нет связи, проверь интернет")
            if (this is Done) return tr("Сервер не ответил, попробуй ещё раз")
            val s = this as Status
            if (notVerified) return tr("Сначала подтверди почту")
            if (s.reason == "own_code") return tr("Это твоя собственная ссылка")
            if (s.code == 400 && s.reason == "code") return tr("Не похоже на ссылку-приглашение")
            if (s.reason == "book_full") return tr("В списке уже 200 человек")
            if (tooManyClose) return tr("Рядом уже 12 человек: сначала убери кого-нибудь.")
            if (s.reason == "no_token") return tr("Подключи заново по коду")
            if (s.reason == "too_many_devices") return tr("Устройств уже много, отключи лишние")
            return when (s.code) {
                401 -> tr("Сервер не принял вход, попробуй чуть позже")
                404 -> tr("Не нашли")
                409 -> tr("Уже есть в списке")
                429 -> tooManyText(s.retryAfter)
                else -> tr("Сервер не ответил, попробуй ещё раз")
            }
        }
}

/** A 429 in words: how long to wait, roughly (spec 2026-12-10-apps-as-devices, C). */
fun tooManyText(retryAfter: Int?): String = when {
    retryAfter == null -> tr("Слишком много попыток, попробуй через час")
    retryAfter <= 90 -> tr("Слишком много попыток, попробуй через минуту")
    retryAfter <= 1200 -> tr("Слишком много попыток, попробуй через несколько минут")
    else -> tr("Слишком много попыток, попробуй через час")
}

/** A 429's seconds to wait: `retry_after` in the body, else the `Retry-After` header (seconds only). */
fun retryAfterOf(body: JsonObject?, header: String?): Int? =
    (body?.get("retry_after") as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        ?: header?.trim()?.toIntOrNull()

val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .build()
