package xendroid.compose.screens

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xendroid.compose.AppContainer
import xendroid.compose.shots.Fixture
import xendroid.compose.shots.Phone
import xendroid.compose.shots.ShotApp
import xendroid.compose.shots.app
import xendroid.compose.shots.shot
import xendroid.compose.ui.compress.GameCompressViewModel
import xendroid.compose.ui.design.InputMode
import xendroid.compose.ui.x360.InterfaceStyle
import xendroid.compose.ui.x360.X360Dashboard
import xendroid.compose.ui.x360.X360ExperienceStore
import xendroid.compose.ui.x360.X360Links

/** The console dashboards over the sample library, driven by the pad's keys: what each tile opens is recorded. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = ShotApp::class)
class NxeShots {
    @get:Rule val compose = createComposeRule()
    private val opened = ArrayList<String>()

    private fun links() = X360Links(
        onOpenGameSettings = { opened += "game:${it.titleId}" }, onOpenSettings = { opened += "settings" },
        onOpenSettingsSection = { opened += "section:$it" }, onOpenProfiles = { opened += "profiles" }, onOpenControls = { opened += "controls" },
        onOpenDrivers = { opened += "drivers" }, onOpenContent = { opened += "content" }, onOpenInstallContent = { opened += "install" },
        onOpenGameFolders = { opened += "folders" }, onOpenDiagnostics = { opened += "diagnostics" }, onOpenBenchmark = { opened += "benchmark" },
        onOpenPhoneController = { opened += "phone" }, onOpenControllerTest = { opened += "test" }, onOpenTouchEditor = { opened += "touch" },
        onOpenUpdates = { opened += "updates" }, onOpenAbout = { opened += "about" }, onInstallFromDisc = {}, onExitExperience = { opened += "exit" },
    )

    @Before fun style() = X360ExperienceStore.setStyle(Fixture.context, InterfaceStyle.NXE)

    @After fun back() = X360ExperienceStore.setStyle(Fixture.context, InterfaceStyle.STANDARD)

    private fun dashboard(style: InterfaceStyle = InterfaceStyle.NXE) {
        X360ExperienceStore.setStyle(Fixture.context, style)
        X360ExperienceStore.setSoundsEnabled(Fixture.context, false)
        X360ExperienceStore.startupPending = false
        X360ExperienceStore.profilePickPending = false
        X360ExperienceStore.signInPending = false
        val container = AppContainer(Fixture.context)
        val vm = Fixture.library(container)
        val compress = container.gameCompressViewModelFactory().create(GameCompressViewModel::class.java)
        compose.app(InputMode.CONTROLLER) { X360Dashboard(vm, compress, links()) }
        Fixture.settle()
        compose.waitForIdle()
    }

    private fun press(vararg codes: Int) {
        for (code in codes) {
            for (action in listOf(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.ACTION_UP)) {
                compose.onRoot().performKeyPress(KeyEvent(AndroidKeyEvent(action, code)))
            }
            compose.waitForIdle()
            Fixture.settle(3)
        }
        compose.waitForIdle()
    }

    private val up = AndroidKeyEvent.KEYCODE_DPAD_UP
    private val down = AndroidKeyEvent.KEYCODE_DPAD_DOWN
    private val left = AndroidKeyEvent.KEYCODE_DPAD_LEFT
    private val right = AndroidKeyEvent.KEYCODE_DPAD_RIGHT
    private val a = AndroidKeyEvent.KEYCODE_DPAD_CENTER

    @Config(qualifiers = Phone.LAND) @Test fun home() { dashboard(); compose.shot("nxe/home") }
    @Config(qualifiers = Phone.PORT) @Test fun homePortrait() { dashboard(); compose.shot("nxe/home-port") }
    @Config(qualifiers = "w832dp-h468dp-land-night-xhdpi") @Test fun retroid() {
        dashboard()
        compose.shot("nxe/rp6-home")
        press(right)
        compose.shot("nxe/rp6-player")
        press(right, right, right)
        compose.shot("nxe/rp6-games")
    }

    @Config(qualifiers = Phone.LAND) @Test fun channelsAndWhatTheyOpen() {
        dashboard()
        // Up from home is search, and up again goes round to settings.
        press(up, up)
        compose.shot("nxe/settings")
        press(a)
        assertEquals(listOf("settings"), opened)
        press(right, a)
        assertEquals("section:app:ui", opened.last())
        // Down twice: round again to home.
        press(up)
        compose.shot("nxe/apps")
        press(a, right, a, right, a)
        assertEquals(listOf("content", "install", "drivers"), opened.takeLast(3))
        press(up)
        compose.shot("nxe/games")
        press(up)
        compose.shot("nxe/social")
        press(right, a)
        assertEquals("profiles", opened.last())
    }

    /** Every tile the 2012 dashboard's settings and apps channels have is in this one's rows, and opens the same thing. */
    @Config(qualifiers = Phone.LAND) @Test fun everyToolIsReached() {
        dashboard()
        press(up, up, up)
        repeat(13) { press(a, right) }
        assertEquals(
            setOf("content", "install", "drivers", "controls", "touch", "diagnostics", "benchmark", "updates", "about", "folders", "phone", "test"),
            opened.toSet(),
        )
    }

    @Config(qualifiers = Phone.LAND) @Test fun libraryAndGamePage() {
        dashboard()
        press(right, right, a)
        compose.shot("nxe/library")
        press(right, right)
        compose.shot("nxe/library-moved")
        press(AndroidKeyEvent.KEYCODE_BUTTON_X)
        compose.shot("nxe/game")
    }

    @Config(qualifiers = Phone.LAND) @Test fun guide() {
        dashboard()
        compose.onAllNodesWithContentDescription("guia", useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        compose.shot("nxe/guide")
        press(right, down)
        compose.shot("nxe/guide-settings")
        press(left, left)
        compose.shot("nxe/guide-games")
    }

    @Config(qualifiers = Phone.LAND) @Test fun metroStillStands() { dashboard(InterfaceStyle.METRO); compose.shot("nxe/metro-home") }
}
