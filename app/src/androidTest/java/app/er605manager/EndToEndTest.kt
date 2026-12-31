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

    private fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command),
    ).use { it.readBytes() }

    private fun radios(on: Boolean) = listOf("wifi", "data").forEach { shell("svc $it ${if (on) "enable" else "disable"}") }

    @Test fun wholeApp() {
        // A tap could land on a message bar that's covering the button.
        fun press(label: String) {
            val button = hasText(label) and hasClickAction()
            // Buttons are off while a change is being saved.
            // A list only holds the rows on the screen, and a closing keyboard moves them, so this scrolls again like a person would.
            fun there() = ui.onAllNodes(button and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            fun find() = ui.waitUntil(20_000) {
                if (!there()) runCatching { ui.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(button) }
                there()
            }
            find()
            runCatching { ui.onNode(button).performScrollTo() }
            ui.waitForIdle()
            find()
            ui.onNode(button).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        val opened = androidx.lifecycle.ViewModelProvider(ui.activity)[MainViewModel::class.java]
        val notes = "<h2>Latest Version</h2><p>ER605(UN)_V2.30_2.4.11 Build 20261112</p><h2>Release Note</h2><p>New Features</p><p>1. A pretend feature</p>" +
            "<p>Bug Fixed</p><p>1. A pretend bug</p><p>2. Another pretend bug</p><a>Read More</a>"
        opened.fetch = { _, _ -> notes.toByteArray() }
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
        wait("Firmware 2.4.11 is available")
        shot("update-notice")
        press("See what's new")
        wait("Another pretend bug")
        shot("release-notes")
        tab("Home")
        press("Not now")
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Not now").fetchSemanticsNodes().isEmpty() }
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
        wait("Reserve also names it My_phone on the router")
        wait("Joined or renewed")
        wait("Lease time on LAN")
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
        press("Pixel-9")
        press("Change icon")
        shot("icons")
        ui.onNodeWithContentDescription("Phone icon").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Phone icon").assertDoesNotExist()
        ui.onNodeWithText("Phone").assertExists()
        androidx.test.espresso.Espresso.pressBack()
        press("Porch camera")
        press("Change icon")
        ui.onNodeWithContentDescription("Camera icon").performScrollTo().performClick()
        androidx.test.espresso.Espresso.pressBack()
        ui.waitForIdle()
        shot("device-icons")
        press("Porch camera")
        type("Name", "Front door ₹")
        wait("Save changes that to Front_door")
        press("Save")
        wait("Saved on the router as Front_door")
        press("Front door ₹")
        wait("On the router it's Front_door")
        wait("Calls itself")
        shot("reserved-device")
        androidx.test.espresso.Espresso.pressBack()
        ui.waitForIdle()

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
        press("Data usage")
        wait("Nothing is being counted")
        shot("usage-off")
        flip("Monitor devices")
        wait("Turn on monitoring?")
        shot("usage-ask")
        ui.onNodeWithText("Turn on").performClick()
        wait("9.0 MB/s")
        wait("Work-laptop")
        wait("2.46 GB")
        ui.onNodeWithText("192.168.10.1").assertDoesNotExist()
        shot("usage")
        press("Most data")
        ui.onNodeWithContentDescription("Back").performClick()
        press("Speed limits")
        wait("Data usage needs this on")
        wait("No limits")
        ui.onNode(hasContentDescription("Speed limits") and isToggleable()).assertIsNotEnabled()
        ui.onNodeWithContentDescription("Add limit").performClick()
        press("Home server")
        type("Download Mbps", "1000")
        press("Save")
        wait("↓ 1000 Mbps   ↑ 1000 Mbps")
        press("Home server")
        press("Delete")
        ui.onNodeWithText("Remove").performClick()
        wait("No limits")
        ui.onNodeWithContentDescription("Back").performClick()
        press("Data usage")
        wait("9.0 MB/s")
        ui.waitUntilAtLeastOneExists(hasContentDescription("Monitor devices") and isToggleable() and isEnabled(), 20_000)
        flip("Monitor devices")
        wait("Nothing is being counted")
        ui.onNodeWithContentDescription("Back").performClick()
        press("Speed limits")
        wait("No limits")
        wait("Off. Nothing below is applied.")
        ui.onNodeWithContentDescription("Add limit").performClick()
        press("Front door ₹")
        type("Download Mbps", "0")
        ui.onNodeWithText("Save").assertIsNotEnabled()
        type("Download Mbps", "2.5")
        shot("new-limit")
        press("Save")
        wait("↓ 2.5 Mbps   ↑ 1000 Mbps")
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
        wait("WAN1  →  WAN/LAN2")
        flip("Load balancing")
        wait("Load balancing is off")

        ui.onNodeWithContentDescription("Back").performClick()
        press("Firewall")
        wait("Everyone except IPGROUP_ADMIN  →  IPGROUP_ONT")
        for (name in listOf("IPGROUP_ANY", "IPGROUP_IOT")) {
            ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
            ui.onNode(hasText(name) and hasClickAction()).assertDoesNotExist()
        }
        ui.onAllNodesWithText("Read only").assertCountEquals(2)
        shot("firewall")
        press("IPGROUP_ADMIN")
        wait("Used by ONT_Access_Control")
        ui.onNode(hasText("Home server", substring = true) and hasClickAction()).performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        shot("firewall-group")
        press("Save")
        wait("Group saved")
        wait("Home server")
        ui.onNodeWithContentDescription("Add rule").performClick()
        type("Name", "Guard")
        press("Between local networks")
        // The first one is under From, the second under To.
        ui.onAllNodes(hasText("IoT network") and hasClickAction())[0].performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitForIdle()
        press("The router")
        type("Position in the list", "1")
        shot("firewall-rule")
        press("Save")
        wait("could lock you out")
        ui.onNodeWithText("Save anyway").performClick()
        wait("IoT  →  The router")
        shot("firewall-rules")
        press("Guard")
        press("Delete")
        ui.onNode(hasText("Delete") and hasAnySibling(hasText("Cancel"))).performClick()
        wait("Rule deleted")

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
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNode(hasContentDescription("Fibre ONTs") and isToggleable()).performClick()
        press("WAN1")
        type("ONT address", "8.8.8.8")
        wait("Must be a private address")
        type("ONT address", "10.0.2.2:8444")
        type("ONT password", "wrong")
        shot("ont-setup")
        press("Save")
        wait("The ONT refused this password")
        press("WAN1")
        type("ONT password", "ont-password !")
        press("Save")
        val app = androidx.lifecycle.ViewModelProvider(ui.activity)[MainViewModel::class.java]
        ui.waitUntil(30_000) { app.state.value.onts["WAN1"]?.reading != null }
        check(app.state.value.onts["WAN1"]?.problem == null)
        shot("ont-settings")
        // Nothing answers here, as when away from home, so only Settings mentions it.
        press("WAN/LAN2")
        type("ONT address", "10.0.2.2:9")
        type("ONT password", "x")
        press("Save")
        wait("Can't be reached from here")
        ui.onNodeWithContentDescription("Back").performClick()
        tab("Home")
        val list = ui.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("RX -29.59 dBm", substring = true))
        wait("Too low")
        ui.onNodeWithText("Can't read the ONT", substring = true).assertDoesNotExist()
        shot("ont-home")
        press("WAN1")
        wait("Address range")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("WAN1 ONT"))
        wait("34.4 °C")
        wait("2.47 dBm")
        wait("44%")
        shot("ont-status")
        ui.onNodeWithText("WAN/LAN2 ONT").assertDoesNotExist()
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Rename WAN1"))
        ui.onNodeWithContentDescription("Rename WAN1").performClick()
        type("Name", "WAN/LAN2")
        wait("Another connection has this name")
        type("Name", "Alliance Fiber")
        shot("rename-wan")
        press("Save")
        wait("Named Alliance Fiber")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Alliance Fiber ONT"))
        shot("renamed-wan")
        tab("More")
        press("Port forwarding")
        wait("Game_server")
        press("Game_server")
        wait("Open on")
        ui.onNodeWithText("Alliance Fiber").assertExists()
        androidx.test.espresso.Espresso.pressBack()
        ui.onNodeWithContentDescription("Back").performClick()
        press("UPnP")
        wait("Alliance Fiber")
        ui.onNodeWithContentDescription("Back").performClick()
        press("Firewall")
        press("ONT_Access_Control")
        wait("Coming in from Alliance Fiber")
        androidx.test.espresso.Espresso.pressBack()
        tab("VPN")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Custom  ·  Alliance Fiber"))
        tab("Home")
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Alliance Fiber"))
        shot("home-renamed")
        tab("More")
        press("Load balancing and failover")
        wait("Alliance Fiber  →  WAN/LAN2")
        shot("balance-renamed")
        // Settings goes back to the page it was opened from.
        tab("Devices")
        ui.onNodeWithContentDescription("Settings").performClick()
        val lock = hasContentDescription("App lock") and isToggleable()
        val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[MainViewModel::class.java]
        fun pin() {
            Thread.sleep(3_000)
            shell("input text 1234")
            shell("input keyevent 66")
        }
        ui.onNode(lock).performClick()
        wait("Set up a screen lock on this phone first")
        shell("locksettings set-pin 1234")
        try {
            ui.onNode(lock).performClick()
            pin()
            ui.waitUntil(20_000) { vm.state.value.lockOn }
            shot("app-lock")
            vm.lockAfter = 0
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            wait("ER605 Manager is locked")
            ui.onNodeWithText("Theme").assertDoesNotExist()
            Thread.sleep(2_000)
            shot("locked")
            check(vm.state.value.locked)
            pin()
            ui.waitUntil(20_000) { !vm.state.value.locked }
            ui.waitUntil(60_000) { vm.state.value.phase == Phase.Ready }
            wait("Theme")
            vm.lockAfter = 60_000
            ui.onNode(lock).performClick()
            pin()
            ui.waitUntil(20_000) { !vm.state.value.lockOn }
        } finally {
            shell("locksettings clear --old 1234")
        }
        ui.onNodeWithText("Dark").performScrollTo().performClick()
        shot("settings-dark")
        ui.onNodeWithContentDescription("Back").performClick()
        wait("Pixel-9")
        tab("More")
        shot("more-dark")

        val model = androidx.lifecycle.ViewModelProvider(ui.activity)[MainViewModel::class.java]
        fun back(limit: Long) = try {
            ui.waitUntil(limit) { model.state.value.phase == Phase.Ready }
        } catch (e: Throwable) {
            val now = model.state.value
            throw AssertionError(
                "Still ${now.phase}, away ${now.away}, linked ${now.linked}, reconnecting ${now.reconnecting}, error ${now.error}, wifi " +
                    String(shell("cmd wifi status")).take(300) + " routes " + String(shell("ip route show table all")).lines().filter { "default" in it }, e,
            )
        }
        // Off the network, every page but Settings makes way, and the app recovers without a tap.
        tab("Home")
        radios(false)
        try {
            wait("You're not on Wi-Fi")
            ui.onNodeWithText("Internet is on").assertDoesNotExist()
            shot("away")
            ui.onNode(hasText("Try now") and hasClickAction()).performClick()
            wait("You're not on Wi-Fi")
            ui.onNodeWithContentDescription("Settings").performClick()
            wait("Fibre ONTs")
            ui.onNodeWithContentDescription("Back").performClick()
        } finally {
            radios(true)
        }
        back(120_000)
        wait("Internet is on")

        // The phone drops off Wi-Fi while the router restarts.
        model.restartTime = 12_000
        ui.runOnUiThread { model.reboot() }
        wait("Restarting the router")
        radios(false)
        try {
            wait("Your phone has left Wi-Fi")
            shot("restart-off-wifi")
        } finally {
            radios(true)
        }
        back(150_000)
        wait("Internet is on")
        tab("More")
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
        press("Use my router password")
        wait("the password the router has today")
        ui.onNodeWithText("Password (optional)").assertDoesNotExist()
        shot("backup-same")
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
