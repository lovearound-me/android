package me.lovearound.android

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import me.lovearound.android.ui.AnyoneCircle
import me.lovearound.android.ui.C
import me.lovearound.android.ui.LoveAroundTheme
import me.lovearound.android.widget.Sender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** «Кому-нибудь» between a tap, the server's answer and the socket's `limits`, in every order. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AnyoneLimitsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    /** The server's answer to the request on its way, and how many went. */
    private var answer = CompletableDeferred<Unit>()
    private var requests = 0
    private lateinit var model: AppModel
    /** When the app's socket was opened. */
    private var opened = 0L

    private val went = "Кому-нибудь на свете — улетело ✨"
    private val already = "Кому-нибудь на свете уже улетело в этот час."
    private val noNet = "Не улетело, проверь интернет"

    private val circle get() = compose.onNodeWithContentDescription("Кому-нибудь на свете")

    private fun run(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun says(message: String) { model.stream.handle(message, opened); run(200) }
    private fun limits(seconds: Int) = says("""{"type":"limits","anyone_in":$seconds}""")
    private fun tap() { circle.performClick(); run(200) }
    private fun accepted() { answer.complete(Unit); run(200) }
    private fun fails(e: Exception) { answer.completeExceptionally(e); run(200) }

    private fun noMinutes() = compose.onNodeWithText("через", substring = true, useUnmergedTree = true).assertDoesNotExist()
    private fun ready() { noMinutes(); circle.assertIsEnabled() }
    private fun waits(minutes: Int) {
        compose.onNodeWithText("через $minutes мин", useUnmergedTree = true).assertExists()
        circle.assertIsNotEnabled()
    }
    private fun flying() {
        noMinutes()
        circle.assertIsNotEnabled()
        assertTrue(model.sendingAnyone)
        assertNull(model.outgoing)
        assertNull(model.justSent)
    }
    private fun flew() {
        assertFalse(model.sendingAnyone)
        assertEquals(went, model.outgoing?.text)
        assertEquals(AppModel.ANYONE_ID, model.justSent)
        assertNull(model.toast)
        waits(60)
    }
    private fun didNotFly(toast: String) {
        assertFalse(model.sendingAnyone)
        assertNull(model.outgoing)
        assertNull(model.justSent)
        assertEquals(toast, model.toast?.text)
    }
    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/anyone/$name.png")

    @Before fun show() {
        WidgetData.onChange = {}
        Strings.init(context, "ru")
        model = AppModel(context, null, signalAnyone = { requests++; answer.await() })
        opened = SystemClock.elapsedRealtime()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LoveAroundTheme { Box(Modifier.background(C.paper).padding(16.dp)) { AnyoneCircle(model) } }
        }
        run(100)
        ready()
    }

    // The socket's word alone

    @Test fun sentFromAnotherDeviceTheCircleWaitsAtOnce() {
        shot("ready")
        limits(3540)
        waits(59)
        shot("waiting")
        assertNull(model.outgoing)
        assertNull(model.toast)
    }

    @Test fun zeroMakesItReadyAtOnce() {
        limits(3540)
        limits(0)
        ready()
    }

    @Test fun anythingButSecondsWithinTheHourIsSkipped() {
        limits(1800)
        for (bad in listOf("\"0\"", "null", "true", "0.5", "-1", "3601", "99999999999", "{}", "[0]")) {
            says("""{"type":"limits","anyone_in":$bad}""")
            waits(30)
        }
        says("""{"type":"limits"}""")
        waits(30)
    }

    /** An older server, or one that could not read the time: `ready` and nothing after it. */
    @Test fun withoutLimitsWhatWasKnownStays() {
        limits(1800)
        says("""{"type":"ready"}""")
        waits(30)
    }

    @Test fun theWidgetsAndTheQuickSettingKnowIt() {
        limits(3540)
        assertEquals(59, AnyoneWait.of(context).minutes())
        assertEquals(already, runBlocking { Sender.send(context, WidgetData.ANYONE) })
        limits(0)
        assertNull(AnyoneWait.of(context).minutes())
    }

    // The answer, from a server without `limits`

    @Test fun itFliesOnlyOnceTheServerTookIt() {
        tap()
        flying()
        shot("sending")
        circle.performClick()
        model.sendToAnyone(androidx.compose.ui.graphics.Color.Red)
        run(5000)
        flying()
        assertEquals(1, requests)
        accepted()
        flew()
        run(400)
        shot("sent")
        run(AppModel.SEND_GLOW_MS)
        assertNull(model.outgoing)
        waits(60)
    }

    @Test fun refusedItOnlySaysSoWithTheServersTime() {
        tap()
        fails(ApiError.Status(429, "too many", "too_many", retryAfter = 25 * 60))
        didNotFly(already)
        waits(25)
    }

    @Test fun withoutANetworkItMayBeTappedAgain() {
        tap()
        fails(ApiError.Network)
        didNotFly(noNet)
        ready()
        answer = CompletableDeferred()
        tap()
        accepted()
        assertEquals(2, requests)
        assertEquals(went, model.outgoing?.text)
    }

    // Both, in either order

    @Test fun limitsBeforeTheAnswer() {
        tap()
        limits(3600)
        // Still on its way: no «через 60 мин» before «улетело».
        flying()
        accepted()
        flew()
    }

    @Test fun limitsAfterTheAnswer() {
        tap()
        accepted()
        val glow = model.outgoing
        limits(3600)
        flew()
        assertEquals(glow, model.outgoing)
    }

    @Test fun anOldZeroAroundTheAnswerChangesNothing() {
        tap()
        limits(0)
        flying()
        accepted()
        limits(0)
        flew()
    }

    @Test fun sentFromAnotherDeviceDuringTheSend() {
        tap()
        limits(3600)
        fails(ApiError.Status(429, "too many", "too_many", retryAfter = 3599))
        didNotFly(already)
        waits(60)
    }

    @Test fun aLostAnswerKeepsTheHourTheSocketTold() {
        tap()
        limits(3600)
        fails(ApiError.Network)
        didNotFly(noNet)
        waits(60)
    }

    @Test fun limitsAfterALostAnswer() {
        tap()
        fails(ApiError.Network)
        limits(3600)
        waits(60)
    }

    @Test fun anAnswerAfterSigningOutIsNobodys() {
        tap()
        model.signOut()
        run(100)
        ready()
        accepted()
        assertNull(model.outgoing)
        ready()
    }
}
