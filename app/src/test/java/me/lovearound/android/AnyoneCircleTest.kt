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
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import me.lovearound.android.ui.AnyoneCircle
import me.lovearound.android.ui.C
import me.lovearound.android.ui.LoveAroundTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** «Кому-нибудь» counts its hour down by itself, with nothing else happening in the app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AnyoneCircleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    /** How far the circle's clock is from the real one, by which the model notes the send. */
    private var ahead = Duration.ZERO

    private val circle get() = compose.onNodeWithContentDescription("Кому-нибудь на свете")
    private fun waits(minutes: Int) {
        compose.onNodeWithText("через $minutes мин", useUnmergedTree = true).assertExists()
        circle.assertIsNotEnabled()
    }
    private fun ready() {
        compose.onNodeWithText("через", substring = true, useUnmergedTree = true).assertDoesNotExist()
        circle.assertIsEnabled()
    }

    /** The app's timers run for this long; the clock on the wall is `ahead`'s. */
    private fun run(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    @Before fun show() {
        Strings.init(context, "ru")
        val model = AppModel(context, Demo("home"))
        compose.mainClock.autoAdvance = false
        // The circle's last look at the clock is 20 seconds old when the heart goes.
        ahead = Duration.ofSeconds(-20)
        compose.setContent {
            LoveAroundTheme {
                Box(Modifier.background(C.paper).padding(16.dp)) { AnyoneCircle(model, clock = { SystemClock.elapsedRealtime() + ahead.toMillis() }) }
            }
        }
        run(100)
        ready()
        ahead = Duration.ZERO
        circle.performClick()
        run(100)
        waits(60)
        // The glow ends, and with it the last thing that would draw the circle again.
        run(AppModel.SEND_GLOW_MS + 1000)
        waits(60)
    }

    @Test fun theMinutesGoDownAndTheCircleComesBack() {
        ahead = Duration.ofMinutes(30)
        run(30_100)
        waits(30)
        ahead = Duration.ofMinutes(61)
        run(30_100)
        ready()
    }

    /** Behind, the process lives on but its timers may sleep: the circle is right at once, not at the next tick. */
    @Test fun backAfterTwoHoursItIsReadyAtOnce() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ahead = Duration.ofHours(2)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        run(500)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/anyone/two-hours-later.png")
        ready()
    }
}
