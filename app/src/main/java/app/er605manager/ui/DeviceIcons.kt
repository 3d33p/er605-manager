package app.er605manager.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.er605manager.*
import app.er605manager.R
import app.er605manager.core.*

/** Icons a device can be given. The name is what's saved, so renaming one here would lose it. */
enum class DeviceIcon(val label: String, @param:DrawableRes val image: Int) {
    Phone("Phone", R.drawable.ic_dev_phone),
    Tablet("Tablet", R.drawable.ic_dev_tablet),
    Laptop("Laptop", R.drawable.ic_dev_laptop),
    Desktop("Desktop", R.drawable.ic_dev_desktop),
    Console("Game console", R.drawable.ic_dev_console),
    Tv("TV", R.drawable.ic_dev_tv),
    Streamer("Streaming box", R.drawable.ic_dev_streamer),
    Speaker("Speaker", R.drawable.ic_dev_speaker),
    Watch("Watch", R.drawable.ic_dev_watch),
    Printer("Printer", R.drawable.ic_dev_printer),
    Router("Router", R.drawable.ic_dev_router),
    AccessPoint("Access point", R.drawable.ic_dev_access_point),
    NetworkSwitch("Network switch", R.drawable.ic_dev_network_switch),
    Server("Server", R.drawable.ic_dev_server),
    Nas("Storage", R.drawable.ic_dev_nas),
    Board("Mini computer", R.drawable.ic_dev_board),
    Camera("Camera", R.drawable.ic_dev_camera),
    Doorbell("Doorbell", R.drawable.ic_dev_doorbell),
    Lock("Door lock", R.drawable.ic_dev_lock),
    Gate("Gate", R.drawable.ic_dev_gate),
    Plug("Plug", R.drawable.ic_dev_plug),
    Switch("Smart switch", R.drawable.ic_dev_switch),
    Light("Light", R.drawable.ic_dev_light),
    Fan("Fan", R.drawable.ic_dev_fan),
    Ac("AC", R.drawable.ic_dev_ac),
    Purifier("Air purifier", R.drawable.ic_dev_purifier),
    Heater("Water heater", R.drawable.ic_dev_heater),
    Thermostat("Thermostat", R.drawable.ic_dev_thermostat),
    Fridge("Fridge", R.drawable.ic_dev_fridge),
    Washer("Washing machine", R.drawable.ic_dev_washer),
    Vacuum("Vacuum", R.drawable.ic_dev_vacuum),
    Inverter("Inverter", R.drawable.ic_dev_inverter),
    Solar("Solar", R.drawable.ic_dev_solar),
    Meter("Energy meter", R.drawable.ic_dev_meter),
    Sensor("Sensor", R.drawable.ic_dev_sensor),
    Hub("Smart home hub", R.drawable.ic_dev_hub),
    ;

    companion object {
        fun of(name: String?) = entries.find { it.name == name }
    }
}

/** The icon chosen for the device with this MAC address, if there is one. */
fun UiState.iconOf(mac: String?): Int? = DeviceIcon.of(icons[mac])?.image

/** What the device list shows without a choice: a pin for a reserved address. */
fun usualIcon(device: Device) = if (device.reservation != null) R.drawable.ic_pin else R.drawable.ic_devices

@Composable
fun IconPicker(device: Device, state: UiState, model: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    val chosen = DeviceIcon.of(state.icons[device.mac])
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { open = !open },
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Surface(
            Modifier.size(40.dp), CircleShape, if (device.reservation != null) colors.primaryContainer else colors.surfaceContainerHighest,
            if (device.reservation != null) colors.onPrimaryContainer else colors.onSurfaceVariant,
        ) { Box(contentAlignment = Alignment.Center) { AppIcon(chosen?.image ?: usualIcon(device), modifier = Modifier.size(22.dp)) } }
        Text(if (open) "Pick an icon" else "Change icon", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(chosen?.label ?: "Standard", color = colors.onSurfaceVariant)
    }
    if (open) FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(8.dp)) {
        fun pick(icon: DeviceIcon?) {
            model.setIcon(device.mac, icon?.name)
            open = false
        }
        IconCell("Standard", usualIcon(device), chosen == null) { pick(null) }
        DeviceIcon.entries.forEach { icon -> IconCell(icon.label, icon.image, chosen == icon) { pick(icon) } }
    }
}

@Composable
private fun IconCell(label: String, @DrawableRes image: Int, on: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.width(80.dp).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "$label icon"
                selected = on
            }.padding(vertical = 8.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        Surface(
            Modifier.size(48.dp), CircleShape, if (on) colors.primary else colors.surfaceContainerHighest, if (on) colors.onPrimary else colors.onSurfaceVariant,
        ) { Box(contentAlignment = Alignment.Center) { AppIcon(image) } }
        Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, minLines = 2, maxLines = 2)
    }
}
