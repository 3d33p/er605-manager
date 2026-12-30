package app.er605manager

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test

/** Walks through the app against tools/mock_router.py running on the computer. */
@OptIn(ExperimentalTestApi::class)
class EndToEndTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var shots = 0

    private fun shot(name: String) {
        ui.waitForIdle()
        Thread.sleep(700)
        val i = InstrumentationRegistry.getInstrumentation()
        val folder = File(i.targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(folder, "%02d-%s.png".format(++shots, name)).outputStream().use {
            i.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun wait(text: String) = ui.waitUntilAtLeastOneExists(hasText(text, substring = true), 20_000)
    private fun tab(name: String) = ui.onNode(hasText(name) and hasClickAction() and isSelectable()).performClick()
    private fun type(label: String, value: String) =
        ui.onNode(hasText(label) and hasSetTextAction()).performScrollTo().performTextReplacement(value)

    @Test fun wholeApp() {
        shot("sign-in")
        type("Router address", "10.0.2.2:8443")
        type("Password", "wrong")
        ui.onNode(hasText("Sign in") and hasClickAction()).performScrollTo().performClick()
        wait("Trust this router?")
        shot("trust")
        ui.onNodeWithText("Trust").performClick()
        wait("Wrong username or password")
        type("Router address", "10.0.2.2:8443")
        type("Password", "test-password")
        ui.onNode(hasText("Sign in") and hasClickAction()).performScrollTo().performClick()
        wait("Internet is on")
        shot("home")
        // Rotating must keep the session, because the router refuses a second one.
        ui.activityRule.scenario.recreate()
        wait("Internet is on")
        Thread.sleep(6000)
        ui.onNodeWithText("Retry").assertDoesNotExist()

        tab("Devices")
        wait("Pixel-9")
        shot("devices")
        ui.onNodeWithText("Pixel-9").performClick()
        type("Name", "My phone")
        type("Reserved address", "192.168.0.300")
        ui.onNodeWithText("Save").assertIsNotEnabled()
        type("Reserved address", "192.168.0.20")
        shot("reserve")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        wait("My phone")
        wait("Reserved 192.168.0.20")
        ui.onNodeWithText("My phone").performScrollTo().performClick()
        ui.onNodeWithText("Remove").performScrollTo().performClick()
        wait("Pixel-9")

        tab("Ports")
        wait("Game_server")
        shot("rules")
        ui.onNodeWithContentDescription("Add rule").performClick()
        type("Name", "Web")
        type("Send to device", "192.168.0.5")
        type("Outside port", "443")
        shot("new-rule")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        wait("TCP+UDP 443")
        ui.onNode(hasContentDescription("Camera") and isToggleable()).performClick()
        wait("Camera is on")
        shot("ports")

        tab("Network")
        wait("Address range")
        shot("network")
        ui.onNodeWithContentDescription("Edit IoT").performScrollTo().performClick()
        type("Lease time in minutes", "240")
        shot("dhcp")
        ui.onNodeWithText("Save").performScrollTo().performClick()
        wait("Saved.")
        wait("4 h")

        tab("VPN")
        wait("Laptop")
        shot("vpn")
        ui.onNode(hasContentDescription("Home") and isToggleable()).performClick()
        wait("Turn off Home?")
        ui.onNodeWithText("Turn off").performClick()
        wait("Home is off")

        // Leaving signs out, or the router would refuse this second sign-in.
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        Thread.sleep(1500)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        tab("Home")
        wait("Internet is on")
        Thread.sleep(6000)
        ui.onNodeWithText("Retry").assertDoesNotExist()
        ui.onNodeWithContentDescription("Settings").performClick()
        shot("settings")
        ui.onNodeWithText("Dark").performClick()
        shot("settings-dark")
        androidx.test.espresso.Espresso.pressBack()
        shot("home-dark")
        ui.onNode(hasScrollAction()).performScrollToNode(hasText("Restart router"))
        shot("home-dark-bottom")
        val model = androidx.lifecycle.ViewModelProvider(ui.activity)[MainViewModel::class.java]
        model.readPage = { throw java.io.IOException("offline") }
        fun check() {
            ui.onNode(hasScrollAction()).performScrollToNode(hasText("Check for firmware update"))
            // A tap could land on a message bar that's covering the button.
            ui.onNodeWithText("Check for firmware update").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        check()
        wait("Couldn't find the newest version")
        shot("update-failed")
        model.readPage = { "ER605(UN)_V2.30_2.4.5 Build 20260721" }
        check()
        wait("You have the newest firmware")
        model.readPage = { "ER605(UN)_V2.30_2.4.11 Build 20261112" }
        check()
        wait("Firmware 2.4.11 is available")
        ui.onNode(hasScrollAction()).performScrollToNode(hasText("Restart router"))
        shot("update")
        for (name in listOf("Devices", "Ports", "Network", "VPN")) {
            tab(name)
            shot("dark-$name")
        }
        tab("Devices")
        wait("Work-laptop")
        ui.onNodeWithText("Work-laptop").performClick()
        shot("dark-sheet")
    }
}
