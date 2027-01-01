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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.R

@Composable
fun LidScreen(model: Model) {
    val cfg by model.config.collectAsState()
    val st by model.status.collectAsState()
    Page(stringResource(R.string.lid_title), stringResource(R.string.lid_subtitle)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile(stringResource(R.string.lid_stat_lid), when (st.gate?.lidClosed) { true -> stringResource(R.string.lid_closed); false -> stringResource(R.string.lid_open); null -> "—" }, Modifier.weight(1f), icon = Icons.Outlined.Laptop)
                StatTile(stringResource(R.string.lid_stat_monitor), stringResource(if (st.externalDisplay) R.string.lid_connected else R.string.common_none), Modifier.weight(1f), icon = Icons.Outlined.DesktopWindows)
                StatTile(stringResource(R.string.lid_stat_charge_sep), when (st.chargeSeparation) { true -> stringResource(R.string.common_on); false -> stringResource(R.string.common_off); null -> "—" }, Modifier.weight(1f),
                    icon = Icons.Outlined.BatteryChargingFull)
            }
        }
        item {
            Section(stringResource(R.string.lid_sec_lid)) {
                SwitchRow(stringResource(R.string.lid_false_wake), cfg.lidFalseWake, { model.set("lid_false_wake", it) }, Icons.Outlined.Laptop,
                    stringResource(R.string.lid_false_wake_sub))
                RowDivider()
                SwitchRow(stringResource(R.string.lid_charge_sep), cfg.lidChargeSeparation, { model.set("lid_charge_sep", it) },
                    Icons.Outlined.BatteryChargingFull,
                    stringResource(R.string.lid_charge_sep_sub))
            }
        }
        item {
            Section(stringResource(R.string.lid_sec_docked), footer = stringResource(R.string.lid_sec_docked_footer)) {
                SwitchRow(stringResource(R.string.lid_display_sleep), cfg.lidDisplaySleep, { model.set("lid_display_sleep", it) },
                    Icons.Outlined.DesktopWindows)
                RowDivider()
                SwitchRow(stringResource(R.string.lid_power_sleep), cfg.lidPowerSleep, { model.set("lid_power_sleep", it) },
                    Icons.Outlined.PowerSettingsNew, stringResource(R.string.lid_power_sleep_sub), tag = stringResource(R.string.tag_experimental))
            }
        }
    }
}
