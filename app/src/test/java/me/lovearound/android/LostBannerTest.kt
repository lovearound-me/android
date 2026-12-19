package me.lovearound.android

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import me.lovearound.android.ui.HomeScreen
import me.lovearound.android.ui.LoveAroundTheme
import org.junit.Assert.assertEquals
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
import java.time.Instant

/** «Нет связи с …» on the home screen goes with its cross or a swipe to either side. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class LostBannerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var model: AppModel

    private val one = "Нет связи с «Котик на полке»"
    private fun text(part: String) = compose.onNodeWithText(part, substring = true, useUnmergedTree = true)
    private val cross get() = compose.onNodeWithContentDescription("Скрыть подсказку")

    /** This banner's: Telegram's, lower, has the same word. */
    private val open get() = compose.onAllNodesWithText("Открыть")[0]

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
        compose.mainClock.advanceTimeBy(1500)
        compose.waitForIdle()
    }

    @Before fun show() {
        Strings.init(context, "ru")
        model = AppModel(context, Demo("hints"))
        compose.setContent { LoveAroundTheme { HomeScreen(model) } }
        settle()
        text(one).assertIsDisplayed()
    }

    /** One more lamp out of touch, as the server's next list would say. */
    private fun another(id: String, hours: Long = 10) {
        model.devices = model.devices.filter { it.id != id } +
            Device(id, "lamp", id, listOf("receive"), Instant.now().minusSeconds(hours * 3600).toString(), listOf("receive"), online = false)
        settle()
    }

    @Test fun theCrossHidesIt() {
        cross.performClick()
        settle()
        text(one).assertDoesNotExist()
        // The device's card and the list go by the devices themselves: still lost.
        assertEquals(listOf("d2"), lostDevices(model.devices).map { it.id })
    }

    @Test fun aSwipeToTheLeftHidesIt() {
        text(one).performTouchInput { swipeLeft() }
        settle()
        text(one).assertDoesNotExist()
    }

    @Test fun aSwipeToTheRightHidesIt() {
        text(one).performTouchInput { swipeRight() }
        settle()
        text(one).assertDoesNotExist()
    }

    @Test fun openLeadsToItsCardAndHidesNothing() {
        open.performClick()
        settle()
        assertEquals(AppModel.Tab.Toys to listOf("d2"), model.tab to model.toysPath)
        assertEquals(listOf("d2"), model.lostToShow.map { it.id })
    }

    @Test fun aSwipeFromOpenHidesAndOpensNothing() {
        open.performTouchInput { swipeLeft(startX = right - 5, endX = right - 600) }
        settle()
        text(one).assertDoesNotExist()
        assertEquals(AppModel.Tab.Hearts, model.tab)
    }

    @Test fun aSwipeUpScrollsAndHidesNothing() {
        val before = text(one).fetchSemanticsNode().positionInRoot.y
        text(one).performTouchInput { swipeUp(startY = bottom, endY = bottom - 300f) }
        settle()
        assertTrue(text(one).fetchSemanticsNode().positionInRoot.y < before - 50)
        assertEquals(listOf("d2"), model.lostToShow.map { it.id })
    }

    @Test fun aShortNudgeBringsItBack() {
        text(one).performTouchInput {
            down(center)
            moveBy(Offset(-60f, 0f), 300)
            moveBy(Offset(-20f, 0f), 400)
            up()
        }
        settle()
        text(one).assertIsDisplayed()
        assertEquals(listOf("d2"), model.lostToShow.map { it.id })
    }

    @Test fun onlyThisBannerHasACross() {
        compose.onAllNodesWithContentDescription("Скрыть подсказку").assertCountEquals(1)
        cross.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test fun anotherLampLostLaterIsShownAlone() {
        text(one).performTouchInput { swipeLeft() }
        settle()
        another("Торшер")
        text(one).assertDoesNotExist()
        text("Нет связи с «Торшер»").assertIsDisplayed()
        cross.performClick()
        settle()
        text("Нет связи с").assertDoesNotExist()
    }

    @Test fun theBannerOfSeveralHidesThemAll() {
        another("Торшер")
        text("Нет связи с устройствами").assertIsDisplayed()
        cross.performClick()
        settle()
        text("Нет связи с").assertDoesNotExist()
    }

    @Test fun signingOutForgetsIt() {
        cross.performClick()
        settle()
        val devices = model.devices
        model.signOut()
        model.devices = devices
        assertEquals(listOf("d2"), model.lostToShow.map { it.id })
    }
}
