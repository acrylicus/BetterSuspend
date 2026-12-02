package io.github.acrylicus.bettersuspend.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.platform.LocalLifecycleOwner  // the lifecycle-compose one finds this by reflection on Compose 1.6, which R8 strips
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Outlined.Home),
    Sleep("Sleep", Icons.Outlined.Bedtime),
    Lid("Lid", Icons.Outlined.Laptop),
    Apps("Apps", Icons.Outlined.Apps),
    Stats("Stats", Icons.Outlined.BarChart),
    Settings("Settings", Icons.Outlined.Settings),
}

@Composable
fun App(model: Model, requestShizuku: () -> Unit) {
    val cfg by model.config.collectAsState()
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { model.refresh(); delay(4_000) }
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val message by model.message.collectAsState()
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); model.consumeMessage() } }

    if (!cfg.riskAck) {
        Welcome(onAccept = { model.set("risk_ack", true) })
        return
    }
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    val update by model.update.collectAsState()
    val prompt by model.prompt.collectAsState()
    if (cfg.setupDone && prompt) UpdateDialog(update, onUpdate = { model.installUpdate(it) }, onLater = { model.updateLater() }, onSkip = { model.skipUpdate(it) })
    if (!cfg.setupDone) SetupChoice(
        onRecommended = { model.useRecommended(); tab = Tab.Home },
        onConfigure = { model.configureMyself(); tab = Tab.Sleep },
    )
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = maxWidth > maxHeight || maxWidth >= 600.dp
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!rail) NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(selected = tab == t, onClick = { tab = t }, icon = { Icon(t.icon, null) }, label = { Text(t.label) })
                    }
                }
            },
        ) { pad ->
            Row(Modifier.padding(pad).fillMaxSize()) {
                if (rail) NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Spacer(Modifier.height(8.dp))
                    Tab.entries.forEach { t ->
                        NavigationRailItem(selected = tab == t, onClick = { tab = t }, icon = { Icon(t.icon, null) }, label = { Text(t.label) })
                    }
                }
                AnimatedContent(tab, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "tab") { t ->
                    when (t) {
                        Tab.Home -> HomeScreen(model) { tab = it }
                        Tab.Sleep -> SleepScreen(model)
                        Tab.Lid -> LidScreen(model)
                        Tab.Apps -> AppsScreen(model)
                        Tab.Stats -> StatsScreen(model)
                        Tab.Settings -> SettingsScreen(model, requestShizuku)
                    }
                }
            }
        }
    }
}

/** A screen's scrolling column, centred and capped in width so lines stay readable on the wide top screen. */
@Composable
fun Page(title: String, subtitle: String? = null, content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 760.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column(Modifier.padding(start = 4.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall)
                    if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            content()
        }
    }
}

@Composable
private fun Welcome(onAccept: () -> Unit) {
    var ticked by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(contentAlignment = Alignment.Center) {
            LazyColumn(
                Modifier.widthIn(max = 620.dp).fillMaxWidth(),
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item { MoonBadge(size = 56) }
                item {
                    Text("BetterSuspend", style = MaterialTheme.typography.displaySmall)
                    Text(
                        "Close the lid, and the Thor sleeps properly without killing the game you left open.",
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                item {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Bullet("Deep sleep a few seconds after the lid closes: days of standby instead of about one day.")
                            Bullet("Wi-Fi, Bluetooth and background apps can pause while it sleeps, and come back on wake.")
                            Bullet("Uses the Thor's own root service. Switching it off puts everything back to stock.")
                        }
                    }
                }
                item {
                    SwitchRow(
                        "I understand, and I use this at my own risk", ticked, { ticked = it },
                        subtitle = "It changes Android system settings with root access. It has been tested on one Thor (firmware 1.0.0.377). It can't damage the device."
                    )
                }
                item {
                    androidx.compose.material3.Button(onClick = onAccept, enabled = ticked, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                        Text("Continue")
                    }
                }
            }
        }
    }
}

@Composable
private fun Bullet(text: String) = Row {
    Text("•", color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 10.dp))
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

@Composable
fun MoonBadge(size: Int = 48, active: Boolean = true) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(size.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                Icons.Outlined.Bedtime, null, Modifier.size((size * 0.55f).dp),
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** First open: the best-battery preset, or set it up yourself. */
@Composable
private fun SetupChoice(onRecommended: () -> Unit, onConfigure: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = {}, properties = androidx.compose.ui.window.DialogProperties(
        dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 640.dp).padding(24.dp)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("How do you want to set it up?", style = MaterialTheme.typography.headlineSmall)
                Choice(
                    "Use recommended settings",
                    "I don't care, I just want the best possible battery while asleep.",
                    primary = true, onClick = onRecommended
                )
                Choice(
                    "Configure BetterSuspend",
                    "I want to set this up in a certain way.",
                    primary = false, onClick = onConfigure
                )
                Text(
                    "Recommended turns on deep sleep (your game stays open), turns Wi-Fi, Bluetooth, location and scanning off and Battery Saver on " +
                        "while it sleeps, sends it back to sleep if it wakes under a closed lid, and pauses supported apps. " +
                        "Everything is put back when it wakes. You can change any of it later.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun Choice(title: String, text: String, primary: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = MaterialTheme.shapes.large,
        color = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium,
                color = if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
            Text(text, style = MaterialTheme.typography.bodyMedium,
                color = (if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.85f))
        }
    }
}
