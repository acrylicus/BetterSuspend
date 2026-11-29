package io.github.acrylicus.bettersuspend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun LidScreen(model: Model) {
    val cfg by model.config.collectAsState()
    val st by model.status.collectAsState()
    Page("Lid & dock", "Clamshell behaviour for the Thor") {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Lid", when (st.gate?.lidClosed) { true -> "Closed"; false -> "Open"; null -> "—" }, Modifier.weight(1f), icon = Icons.Outlined.Laptop)
                StatTile("Monitor", if (st.externalDisplay) "Connected" else "None", Modifier.weight(1f), icon = Icons.Outlined.DesktopWindows)
                StatTile("Charging Separation", when (st.chargeSeparation) { true -> "On"; false -> "Off"; null -> "—" }, Modifier.weight(1f),
                    icon = Icons.Outlined.BatteryChargingFull)
            }
        }
        item {
            Section("Lid") {
                SwitchRow("Stay asleep under a closed lid", cfg.lidFalseWake, { model.set("lid_false_wake", it) }, Icons.Outlined.Laptop,
                    "If a button press wakes the Thor while the lid is shut, it goes straight back to sleep, and Wi-Fi and the rest stay off.")
                RowDivider()
                SwitchRow("Charge normally with the lid closed", cfg.lidChargeSeparation, { model.set("lid_charge_sep", it) },
                    Icons.Outlined.BatteryChargingFull,
                    "When the screen goes off with the lid closed, Charging Separation turns off so the battery charges. It comes back on once the lid is open.")
            }
        }
        item {
            Section("Docked (lid closed, monitor connected)", footer = "With a monitor attached the Thor stays awake with the lid shut; that's treated as docked use.") {
                SwitchRow("Sleep when the monitor is unplugged", cfg.lidDisplaySleep, { model.set("lid_display_sleep", it) },
                    Icons.Outlined.DesktopWindows)
                RowDivider()
                SwitchRow("Power button puts it to sleep", cfg.lidPowerSleep, { model.set("lid_power_sleep", it) },
                    Icons.Outlined.PowerSettingsNew, "While docked with the lid closed.", tag = "Experimental")
            }
        }
    }
}
