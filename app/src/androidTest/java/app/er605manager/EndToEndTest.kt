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
        // A tap could land on a message bar that's covering the button.
        fun press(label: String) = ui.onNode(hasText(label) and hasClickAction()).performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        shot("sign-in")
        type("Router address", "10.0.2.2:8443")
        type("Password", "wrong")
        ui.onNode(hasText("Sign in") and hasClickAction()).performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        wait("Trust this router?")
        shot("trust")
        ui.onNodeWithText("Trust").performClick()
        wait("Wrong username or password")
        type("Router address", "10.0.2.2:8443")
        type("Password", "test-password")
        ui.onNode(hasText("Sign in") and hasClickAction()).performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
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
        ui.onNodeWithText("Reserve").assertIsNotEnabled()
        type("Reserved address", "192.168.0.20")
        shot("reserve")
        ui.onNodeWithText("Reserve").performScrollTo().performClick()
        wait("My phone")
        wait("Reserved 192.168.0.20")
        ui.onNodeWithText("My phone").performScrollTo().performClick()
        ui.onNodeWithText("Unreserve").performScrollTo().performClick()
        // The name lives in the app, so it outlasts the reservation until it's cleared.
        wait("Reservation removed")
        press("My phone")
        wait("the router's name, Pixel-9")
        shot("rename")
        type("Name", "")
        press("Save name")
        wait("Pixel-9")
        press("Porch camera")
        type("Name", "Front door ₹")
        press("Save")
        wait("Front door ₹")

        ui.onNodeWithText("Living-room-TV").performScrollTo().performClick()
        ui.onNodeWithText("Block").performScrollTo().performClick()
        wait("Block Living-room-TV?")
        shot("block")
        ui.onNode(hasText("Block") and hasAnyAncestor(isDialog()) and hasAnySibling(hasText("Cancel"))).performClick()
        wait("Living-room-TV is blocked")
        shot("blocked")
        tab("More")
        press("Blocked devices")
        wait("02:00:00:00:00:06")
        shot("blocked-page")
        press("Living-room-TV")
        type("Name", "Old TV")
        press("Save name")
        wait("Old TV")
        press("Unblock")
        wait("Old TV can connect again")
        wait("No blocked devices")
        tab("Devices")
        wait("Old TV")
        // The first device in the pretend router stands in for this phone.
        ui.onNodeWithText("Access point").performScrollTo().performClick()
        wait("This is the phone you're using")
        androidx.test.espresso.Espresso.pressBack()

        tab("More")
        shot("more")
        press("Port forwarding")
        wait("Game_server")
        wait("Front door ₹")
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

        fun flip(label: String) = ui.onNode(hasContentDescription(label) and isToggleable())
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tab("More")
        press("Speed limits")
        wait("No limits")
        ui.onNodeWithContentDescription("Add limit").performClick()
        press("Front door ₹")
        type("Download Mbps", "0")
        ui.onNodeWithText("Save").assertIsNotEnabled()
        type("Download Mbps", "2.5")
        shot("new-limit")
        press("Save")
        wait("↓ 2.5 Mbps   ↑ No limit")
        wait("Limits below apply")
        ui.onNodeWithContentDescription("Add limit").performClick()
        press("A whole network")
        press("IoT")
        type("Download Mbps", "50")
        type("Upload Mbps", "20")
        press("For each device")
        press("Save")
        wait("For each device")
        shot("limits")
        press("Front door ₹")
        press("Delete")
        ui.onNodeWithText("Remove").performClick()
        wait("Limit removed")
        ui.onNodeWithText("Front door ₹").assertDoesNotExist()

        ui.onNodeWithContentDescription("Back").performClick()
        press("Load balancing and failover")
        wait("About 50%")
        type("WAN1", "3")
        wait("About 75%")
        shot("balance")
        press("Save shares")
        wait("Shares saved")
        flip("Failover to WAN1")
        wait("Failover is on")
        press("WAN/LAN2  →  WAN1")
        shot("failover")
        press("Delete")
        wait("Failover removed")
        press("Add failover")
        press("Save")
        wait("WAN1  →  WAN2")
        flip("Load balancing")
        wait("Load balancing is off")

        ui.onNodeWithContentDescription("Back").performClick()
        press("UPnP")
        wait("Lets apps and game consoles")
        flip("UPnP")
        wait("Turn on UPnP?")
        ui.onNodeWithText("Turn on").performClick()
        wait("Game console")
        wait("Work-laptop")
        ui.onNode(hasText("IoT") and hasClickAction()).performClick()
        wait("UPnP saved")
        shot("upnp")

        ui.onNodeWithContentDescription("Back").performClick()
        press("Scheduled restarts")
        wait("No scheduled restarts")
        ui.onNodeWithContentDescription("Add schedule").performClick()
        shot("new-schedule")
        press("Save")
        wait("Every Sunday at 04:00")
        flip("Every Sunday at 04:00")
        wait("The schedule is off")
        press("Every Sunday at 04:00")
        press("Every month")
        type("Day of the month", "15")
        press("Save")
        wait("Day 15 of the month at 04:00")
        shot("schedules")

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
        press("Add a device")
        type("Name", "Phone")
        wait("Another device has this name")
        type("Name", "Tablet")
        shot("new-peer")
        press("Add")
        wait("Scan from QR code")
        ui.onNodeWithContentDescription("WireGuard code for Tablet").assertExists()
        shot("peer-code")
        press("All internet traffic")
        wait("DNS server")
        press("Remove")
        ui.onNode(hasText("Remove") and hasAnySibling(hasText("Cancel"))).performClick()
        wait("Tablet is removed")
        wait("Laptop")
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
        // Settings goes back to the page it was opened from.
        tab("Devices")
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Dark").performScrollTo().performClick()
        shot("settings-dark")
        ui.onNodeWithContentDescription("Back").performClick()
        wait("Pixel-9")
        tab("More")
        shot("more-dark")

        val model = androidx.lifecycle.ViewModelProvider(ui.activity)[MainViewModel::class.java]
        model.askWhereToSave = false
        model.installTime = 1_000
        val title = "ER605(UN)_V2.30_2.4.11 Build 20261112"
        val link = "https://static.tp-link.com/x/ER605(UN)_V2_2.4.11 Build 20261112.zip"
        var page = ""
        var file = ByteArray(0)
        model.fetch = { url, progress ->
            check(url.endsWith(".zip") || url == "https://support.omadanetworks.com/in/download/firmware/er605/v2.30/") { url }
            progress(0.5f)
            if (page.isEmpty()) throw java.io.IOException("offline")
            if (url.endsWith(".zip")) file else page.toByteArray()
        }
        ui.onNodeWithText("Firmware update").performScrollTo().performClick()
        press("India")
        press("Check for firmware update")
        wait("Couldn't find the newest version")
        page = "ER605(UN)_V2.30_2.4.5 Build 20260721"
        press("Check for firmware update")
        wait("You have the newest firmware")
        page = title
        press("Check for firmware update")
        wait("couldn't match a download")
        page = "$title <a href='$link'>"
        press("Check for firmware update")
        wait("Nothing is installed yet")
        shot("update-found")
        file = zip("GOOD", "v1")
        press("Download and check")
        wait("won't install it")
        shot("update-refused")
        file = zip("BAD!", "v2")
        press("Try again")
        wait("Labelled ER605 v2, UN, 2.4.11")
        ui.onNodeWithText("Install").performScrollTo().assertIsNotEnabled()
        shot("update-checked")
        press("Back up first")
        type("Password (optional)", "too short")
        ui.onNodeWithText("Back up").assertIsNotEnabled()
        type("Password (optional)", "a-good-password")
        shot("backup")
        press("Back up")
        ui.waitUntil(20_000) { model.state.value.backup != null }
        var saved = 0
        ui.runOnUiThread { model.saveBackup { saved = it.size } }
        ui.waitUntil(20_000) { model.state.value.backedUp }
        check(saved == 4096)

        // The router refuses this one, and nothing changes.
        ui.onNodeWithContentDescription("Back").performClick()
        fun install() {
            ui.onNodeWithText("Firmware update").performScrollTo().performClick()
            press("Install")
            wait("Install 2.4.11?")
            shot("install")
            ui.onNode(hasText("Install") and hasAnySibling(hasText("Cancel"))).performClick()
        }
        install()
        wait("The router refused this firmware file")
        file = zip("GOOD", "v2")
        press("Try again")
        wait("Labelled ER605 v2, UN, 2.4.11")
        ui.onNodeWithContentDescription("Back").performClick()
        ui.waitForIdle()
        install()
        wait("Installing the update")
        shot("installing")
        wait("The router now runs 2.4.11")
        wait("Firmware update")
        shot("installed")

        for (name in listOf("Home", "Devices", "Network", "VPN")) {
            tab(name)
            shot("dark-$name")
        }
    }

    /** The pretend router accepts or refuses the file by [mark]. */
    private fun zip(mark: String, family: String) = java.io.ByteArrayOutputStream().also { out ->
        val size = 5_200_000
        val file = java.nio.ByteBuffer.allocate(size).putInt(0, 0xA5A5A5A5.toInt()).putInt(0x14, 0x5A5A5A5A).putInt(0x24, size).array()
        mark.toByteArray().copyInto(file, 0x1040)
        java.util.zip.ZipOutputStream(out).use {
            it.putNextEntry(java.util.zip.ZipEntry("ER605_un_2.4.11_20261112-rel1_common_${family}_up_2026-11-12_10.00.00.bin"))
            it.write(file)
        }
    }.toByteArray()
}
