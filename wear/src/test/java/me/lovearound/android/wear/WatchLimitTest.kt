package me.lovearound.android.wear

import me.lovearound.android.ApiError
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchLimitTest {
    @Test fun aRefusalCarriesItsCodeAndWait() {
        val e = errorOf(429, """{"error":"too many codes, try again later","code":"too_many","retry_after":600}""")
        assertEquals(Triple(429, "too_many", 600), Triple(e.code, e.reason, e.retryAfter))
        assertEquals(null, errorOf(500, "not json").retryAfter)
    }

    @Test fun tooManyCodesSaysWhenToTryAgain() {
        assertEquals("Слишком много попыток, попробуй через минуту", pairingErrorText(errorOf(429, """{"retry_after":40}""")))
        assertEquals("Слишком много попыток, попробуй через несколько минут", pairingErrorText(errorOf(429, """{"retry_after":600}""")))
        assertEquals("Слишком много попыток, попробуй через час", pairingErrorText(errorOf(429, "{}")))
        assertEquals("Нет связи, проверь интернет", pairingErrorText(ApiError.Network))
    }
}
