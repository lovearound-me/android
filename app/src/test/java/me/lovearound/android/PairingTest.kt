package me.lovearound.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** What tells a stale pairing from an ordinary bad link, and which broken POSTs go again. */
class PairingTest {
    @Test fun aDropAfterTheLinkWithTheOldPairingIsStale() {
        for (status in listOf(0x05, 0x06, 0x3D, 133)) assertTrue(StaleBond.dropped(status, linked = true, bondedAtStart = true))
    }

    @Test fun aDropBeforeTheLinkOrWithoutAPairingIsNot() {
        // 133 before the link came up is Android failing a first try.
        assertFalse(StaleBond.dropped(133, linked = false, bondedAtStart = true))
        assertFalse(StaleBond.dropped(0x3D, linked = true, bondedAtStart = false))
        // The toy walked away, or let go of the link itself.
        assertFalse(StaleBond.dropped(0x08, linked = true, bondedAtStart = true))
        assertFalse(StaleBond.dropped(0x13, linked = true, bondedAtStart = true))
    }

    @Test fun aRefusedSubscriptionIsStaleOnlyWithTheOldPairing() {
        for (status in listOf(5, 15, 137)) assertTrue(StaleBond.refused(status, bondedAtStart = true))
        // Without one, the person turned Android's question down.
        assertFalse(StaleBond.refused(5, bondedAtStart = false))
        assertFalse(StaleBond.refused(0x81, bondedAtStart = true))
    }

    @Test fun aBrokenConnectionIsTriedAgainNoNetworkIsNot() {
        assertTrue(Api.Retry.worthIt(SocketException("Connection reset")))
        assertTrue(Api.Retry.worthIt(IOException("unexpected end of stream on https://api.lovearound.me/...")))
        assertTrue(Api.Retry.worthIt(SocketTimeoutException("timeout")))
        assertFalse(Api.Retry.worthIt(UnknownHostException("api.lovearound.me")))
        assertFalse(Api.Retry.worthIt(NoRouteToHostException()))
        assertFalse(Api.Retry.worthIt(IOException("Canceled")))
    }
}
