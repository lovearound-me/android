package me.lovearound.android

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import me.lovearound.android.ui.LoveAroundTheme
import me.lovearound.android.ui.PartPage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class FavoritesButtonTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun onlyAdvertisedButtonsOfferCyclingAndSendingMustBeEnabled() {
        val context: Context = ApplicationProvider.getApplicationContext()
        Strings.init(context, "ru")
        val model = AppModel(context, Demo("button"))
        val board = model.devices.first { it.id == "d4" }
        val about = requireNotNull(board.about)
        model.devices = listOf(board.copy(about = about.copy(parts = about.parts.map { it.copy(targets = null) })))
        compose.setContent { LoveAroundTheme { PartPage(model, "d4", "btn") {} } }
        val choices = compose.onAllNodesWithText("Перебирать избранных")
        choices.assertCountEquals(0)
        compose.runOnIdle { model.devices = listOf(board.copy(capabilities = listOf("receive"))) }
        choices.assertCountEquals(3)
        choices[0].assertIsNotEnabled()
    }

    @Test fun onlyTheSelectedGestureShowsTheHint() {
        val context: Context = ApplicationProvider.getApplicationContext()
        Strings.init(context, "ru")
        val model = AppModel(context, Demo("button"))
        compose.setContent { LoveAroundTheme { PartPage(model, "d4", "btn") {} } }
        val choices = compose.onAllNodesWithText("Перебирать избранных")
        val hint = compose.onNodeWithText("Каждое нажатие", substring = true)
        choices.assertCountEquals(3)
        hint.assertDoesNotExist()
        choices[0].performClick()
        choices[0].assertIsSelected()
        hint.assertExists()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/ru/button-favorites.png")
        compose.onAllNodesWithText("Ничего")[0].performClick()
        hint.assertDoesNotExist()
    }
}
