package me.lovearound.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescriptionExactly
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Duration
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.lovearound.android.ui.LoveAroundTheme
import me.lovearound.android.ui.PartPage
import me.lovearound.android.ui.markOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The light's page: a heart's light and a night light, each with a color row that opens the twelve under itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class NightLightColorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var model: AppModel

    private val row get() = compose.onNodeWithText(tr("Цвет ночника"))
    private val heartRow get() = compose.onNodeWithText(tr("Цвет"))
    private val night get() = compose.onNodeWithText(tr("Ночник между сердечками"))
    private val ring get() = model.devices.first { it.id == "d4" }
    private fun value(setting: String) = ring.value(ring.about!!.parts[0], setting)
    private fun idle(color: String, brightness: Int) = buildJsonObject { put("color", color); put("brightness", brightness) }

    /** The circles of this color among the swatches: the heart's first, then the night light's. */
    private fun swatches(name: String) = compose.onAllNodes(hasContentDescriptionExactly(name)
        .and(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)))

    private fun open(color: String? = "#E5A93B", lang: String = "ru") {
        Strings.init(context, lang)
        model = AppModel(context, Demo("light"))
        model.devices = listOf(Demo.ring().with("ring", "idle", if (color != null) idle(color, 20) else JsonPrimitive("off")))
        compose.setContent { LoveAroundTheme { PartPage(model, "d4", "ring") {} } }
        compose.waitForIdle()
    }

    private fun assertOpen(open: Boolean) {
        swatches("Медовый").assertCountEquals(if (open) 1 else 0)
        // How Android tells «expanded» from «collapsed»: by which of the two can be done.
        row.assert(SemanticsMatcher.keyIsDefined(if (open) SemanticsActions.Collapse else SemanticsActions.Expand))
        row.assert(SemanticsMatcher.keyNotDefined(if (open) SemanticsActions.Expand else SemanticsActions.Collapse))
    }

    /** The mark is a check, white or, on a light color, dark; none of the twelve colors has either in it. */
    private fun SemanticsNodeInteraction.marked(): Boolean {
        performScrollTo()
        val pixels = pixels()
        val middle = pixels.width / 4 until pixels.width * 3 / 4
        return middle.any { x -> middle.any { y -> pixels.getPixel(x, y) in listOf(Color.WHITE, 0xFF2B211D.toInt()) } }
    }

    /** What is drawn where the node is (captureToImage waits for a frame that never comes here). */
    private fun SemanticsNodeInteraction.pixels(): Bitmap {
        val at = fetchSemanticsNode().boundsInRoot
        val page = compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        return compose.runOnIdle {
            val all = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
            page.draw(Canvas(all))
            Bitmap.createBitmap(all, at.left.toInt(), at.top.toInt(), at.width.toInt(), at.height.toInt())
        }
    }

    private fun shot(name: String) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun theRowOpensTheColorsAndClosesThem() {
        open()
        row.performScrollTo()
        assertOpen(false)
        shot("ru/light-night-collapsed")
        row.performClick()
        assertOpen(true)
        swatches("Грифельный")[0].assertIsDisplayed()
        shot("ru/light-night-expanded")
        row.performClick()
        assertOpen(false)
    }

    @Test fun aScreenReaderHearsAButtonItsColorAndOpensIt() {
        open()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        row.assertContentDescriptionEquals("Медовый")
        row.performSemanticsAction(SemanticsActions.Expand)
        assertOpen(true)
        row.performSemanticsAction(SemanticsActions.Collapse)
        assertOpen(false)
    }

    @Test fun aColorChangesOnlyTheNightLightsAndKeepsTheRowOpen() {
        open()
        heartRow.performScrollTo().performClick()
        row.performScrollTo().performClick()
        swatches("Голубой")[1].performScrollTo().performClick()
        assertEquals(idle("#4E9BD8", 20), value("idle"))
        swatches("Шалфей")[1].performClick()
        assertEquals(idle("#6FAE7C", 20), value("idle"))
        assertEquals(Catalog.PINK, value("color").asText)
        row.assertContentDescriptionEquals("Шалфей")
        assertEquals(listOf(false, true), (0..1).map { swatches("Шалфей")[it].marked() })
        // A screen reader hears which one it is.
        swatches("Шалфей")[0].assertIsNotSelected()
        swatches("Шалфей")[1].assertIsSelected()
    }

    @Test fun brightnessAndTheHeartsColorLeaveItsColorAlone() {
        open()
        compose.onNodeWithContentDescription("Яркость ночника").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(70f) }
        heartRow.performScrollTo().performClick()
        swatches("Голубой")[0].performScrollTo().performClick()
        assertEquals("#4E9BD8", value("color").asText)
        assertEquals(idle("#E5A93B", 70), value("idle"))
    }

    /** Kept so by an old server: shown as pink, and sent so. */
    @Test fun aNullColorIsSentAsThePinkItShows() {
        open()
        val old = buildJsonObject { put("color", JsonNull); put("brightness", 20) }
        compose.runOnIdle { model.devices = listOf(Demo.ring().with("ring", "idle", old)) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Яркость ночника").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(70f) }
        assertEquals(idle(Catalog.PINK, 70), value("idle"))
    }

    /** Runs what the page offers now one after another, with no frame between: it isn't drawn anew. */
    private fun atOnce(vararg events: () -> Unit) {
        compose.runOnIdle { events.forEach { it() } }
        compose.waitForIdle()
    }
    private fun tap(node: SemanticsNodeInteraction): () -> Unit {
        val action = node.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        return { action() }
    }
    private fun slide(to: Int): () -> Unit {
        val action = compose.onNodeWithContentDescription("Яркость ночника").fetchSemanticsNode().config[SemanticsActions.SetProgress].action!!
        return { action(to.toFloat()) }
    }

    @Test fun aColorRightAfterTheBrightnessKeepsIt() {
        open()
        row.performScrollTo().performClick()
        atOnce(slide(70), tap(swatches("Голубой")[0]))
        assertEquals(idle("#4E9BD8", 70), value("idle"))
    }

    @Test fun aBrightnessRightAfterTheColorKeepsIt() {
        open()
        row.performScrollTo().performClick()
        atOnce(tap(swatches("Голубой")[0]), slide(70))
        assertEquals(idle("#4E9BD8", 70), value("idle"))
    }

    @Test fun aLateColorDoesNotSwitchItOnAgain() {
        open()
        row.performScrollTo().performClick()
        atOnce(tap(night), tap(swatches("Голубой")[0]))
        assertEquals("off", value("idle").asText)
    }

    @Test fun aLateBrightnessDoesNotSwitchItOnAgain() {
        open()
        atOnce(tap(night), slide(70))
        assertEquals("off", value("idle").asText)
    }

    @Test fun aColorOutsideTheTwelveIsShownAndNoneIsMarked() {
        open("#00FF00")
        row.performScrollTo().performClick()
        row.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        val pixels = row.performScrollTo().pixels()
        assertTrue((0 until pixels.width).any { pixels.getPixel(it, pixels.height / 2) == Color.GREEN })
        assertEquals(emptyList<String>(), Palette.all.map { it.name }.filter { swatches(it)[0].marked() })
    }

    @Test fun switchingOffHidesAndClosesIt() {
        open()
        row.performScrollTo().performClick()
        night.performScrollTo().performClick()
        assertEquals("off", value("idle").asText)
        row.assertDoesNotExist()
        swatches("Медовый").assertCountEquals(0)
        // Back as it was before.
        night.performClick()
        assertEquals(idle("#E5A93B", 20), value("idle"))
        assertOpen(false)
    }

    @Test @Config(qualifiers = "w411dp-h891dp-night-xxhdpi") fun inTheDark() {
        open()
        row.performScrollTo().performClick()
        shot("ru/light-night-dark")
    }

    @Test @Config(qualifiers = "w320dp-h640dp-xxhdpi") fun longWordsOnASmallScreen() {
        open(lang = "de")
        val sliders = listOf("Яркость", "Яркость ночника").map {
            compose.onNodeWithContentDescription(tr(it)).performScrollTo().fetchSemanticsNode()
        }
        val dp = sliders[0].layoutInfo.density.density
        assertTrue(sliders[1].boundsInRoot.width >= 240 * dp)
        assertEquals(sliders[0].boundsInRoot.width, sliders[1].boundsInRoot.width)
        row.performScrollTo().performClick()
        // Each color has its 48 dp, and no two share any of it.
        val circles = Palette.all.map { swatches(it.name)[0].fetchSemanticsNode().boundsInRoot }
        assertTrue(circles.all { it.width >= 47.9f * dp && it.height >= 47.9f * dp })
        assertTrue(circles.indices.none { a -> circles.indices.any { b -> a != b && circles[a].deflate(1f).overlaps(circles[b]) } })
        shot("de/light-night-small")
    }

    @Test fun aNightLightNeverOnBeforeIsDimAndOfTheHeartsColor() {
        open(null)
        night.performScrollTo().performClick()
        assertEquals(idle(Catalog.PINK, 10), value("idle"))
    }

    @Test fun aSwitchIsOneControlWithItsNameAndState() {
        open()
        compose.onAllNodes(isToggleable()).assertCountEquals(2)
        night.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        night.assertIsOn()
        night.performScrollTo().performClick()
        night.assertIsOff()
    }

    /** At least 3:1 on each of the twelve: what a mark needs to be seen. */
    @Test fun theMarkIsSeenOnEveryColor() {
        for (entry in Palette.all) {
            val (dark, light) = listOf(entry.color.luminance(), markOn(entry.color).luminance()).sorted()
            assertTrue("${entry.argb}", (light + 0.05f) / (dark + 0.05f) >= 3f)
        }
    }

    /** What an effect does in time is the device's: only which one, and how bright. */
    @Test fun anEffectAndABrightnessAndNoMore() {
        open(null)
        compose.onNodeWithText(tr("Скорость")).assertDoesNotExist()
        compose.onNodeWithText(tr("Сколько светится")).assertDoesNotExist()
        compose.onNodeWithContentDescription(tr("Яркость")).assertExists()
        shot("ru/light-simple")
    }

    @Test fun aRainbowHasNoColorToPickAndKeepsTheOnePicked() {
        open(null)
        heartRow.assertExists()
        compose.onNodeWithText(tr("Радуга")).performClick()
        heartRow.assertDoesNotExist()
        shot("ru/light-simple-rainbow")
        compose.onNodeWithText(tr("Сердцебиение")).performClick()
        heartRow.assertExists()
        assertEquals(Catalog.PINK, value("color").asText)
    }

    @Test fun aRandomColorIsTheHeartsOnly() {
        open()
        heartRow.performClick()
        shot("ru/light-heart-expanded")
        compose.onNodeWithText(tr("Случайный цвет")).performScrollTo().performClick()
        assertEquals("random", value("color").asText)
        heartRow.assertContentDescriptionEquals("Случайный цвет")
        heartRow.performScrollTo().performClick()
        row.performScrollTo().performClick()
        compose.onNodeWithText(tr("Случайный цвет")).assertDoesNotExist()
        assertEquals(idle("#E5A93B", 20), value("idle"))
    }

    @Test fun aLightThatIsOffForHeartsHidesTheirSettingsAndKeepsThem() {
        open()
        val on = compose.onNodeWithText(tr("Светиться на сердечко"))
        on.performClick()
        heartRow.assertDoesNotExist()
        compose.onNodeWithText(tr("Сердцебиение")).assertDoesNotExist()
        row.assertExists()
        shot("ru/light-heart-off")
        on.performClick()
        heartRow.assertExists()
        assertEquals(Catalog.PINK, value("color").asText)
    }
}
