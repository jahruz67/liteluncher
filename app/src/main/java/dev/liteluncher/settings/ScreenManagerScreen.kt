package dev.liteluncher.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.liteluncher.data.LauncherState
import dev.liteluncher.data.NavigationPrefs
import dev.liteluncher.data.Screen
import dev.liteluncher.data.minimumDesktopPages
import dev.liteluncher.ui.CompactAlertDialog as AlertDialog

private val navigationPresets = listOf(
    "Cross" to Screen.entries.toSet(),
    "Horizontal" to setOf(Screen.HOME, Screen.DESKTOP, Screen.APPS),
    "Vertical" to setOf(Screen.HOME, Screen.SEARCH, Screen.FAVORITES),
    "Home only" to setOf(Screen.HOME)
)

@Composable
fun ScreenManagerScreen(
    state: LauncherState,
    onUpdate: ((LauncherState) -> LauncherState) -> Unit,
    onBack: () -> Unit
) {
    val navigation = state.prefs.navigation
    var showMore by rememberSaveable { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    val setEnabled: (Screen, Boolean) -> Unit = { screen, enabled ->
        if (screen != Screen.HOME) onUpdate { current ->
            val previous = current.prefs.navigation
            val screens = (if (enabled) previous.enabledScreens + screen else previous.enabledScreens - screen) + Screen.HOME
            current.copy(prefs = current.prefs.copy(navigation = previous.copy(enabledScreens = screens, preset = "Custom")))
        }
    }

    SettingsTheme {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text("Screen manager", style = MaterialTheme.typography.titleLarge)
                    Text(if (navigation.fingers == 1) "One finger navigation" else "Two finger navigation",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                // Preserve the spatial navigation map on short and landscape displays.
                val cardWidth = minOf((maxWidth - 88.dp) / 3, (maxHeight - 28.dp) / 5.4f).coerceAtLeast(0.dp)
                val cardHeight = cardWidth * 1.7f
                val gap = 8.dp
                Column(verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = Alignment.CenterHorizontally) {
                    ScreenCard(Screen.SEARCH, Screen.SEARCH in navigation.enabledScreens, setEnabled, Modifier.size(cardWidth, cardHeight))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            listOf(Screen.DESKTOP, Screen.HOME, Screen.APPS).forEach { screen ->
                                ScreenCard(screen, screen == Screen.HOME || screen in navigation.enabledScreens,
                                    setEnabled, Modifier.size(cardWidth, cardHeight))
                            }
                        }
                    }
                    ScreenCard(Screen.FAVORITES, Screen.FAVORITES in navigation.enabledScreens, setEnabled, Modifier.size(cardWidth, cardHeight))
                }
            }
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        ManagerControl("More", Icons.Rounded.MoreHoriz, { showMore = true }, Modifier.fillMaxWidth())
                        DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                            DropdownMenuItem(text = { Text(if (navigation.fingers == 1) "Use two fingers" else "Use one finger") }, onClick = {
                                onUpdate { current -> current.copy(prefs = current.prefs.copy(navigation =
                                    current.prefs.navigation.copy(fingers = if (current.prefs.navigation.fingers == 1) 2 else 1))) }
                                showMore = false
                            })
                            DropdownMenuItem(text = { Text("Infinite navigation: ${if (navigation.infinite) "On" else "Off"}") }, onClick = {
                                onUpdate { current -> current.copy(prefs = current.prefs.copy(navigation =
                                    current.prefs.navigation.copy(infinite = !current.prefs.navigation.infinite))) }
                                showMore = false
                            })
                            HorizontalDivider()
                            navigationPresets.forEach { (name, screens) ->
                                DropdownMenuItem(text = { Text(name) }, onClick = {
                                    onUpdate { current -> current.copy(prefs = current.prefs.copy(navigation =
                                        current.prefs.navigation.copy(preset = name, enabledScreens = screens + Screen.HOME))) }
                                    showMore = false
                                })
                            }
                        }
                    }
                    ManagerControl("Advanced", Icons.Rounded.AddToPhotos, {
                        showAdvanced = true
                    }, Modifier.weight(2f))
                    ManagerControl("Reset", Icons.AutoMirrored.Rounded.RotateLeft, {
                        onUpdate { current -> current.copy(prefs = current.prefs.copy(navigation = NavigationPrefs(),
                            desktop = current.prefs.desktop.copy(pageCount = current.minimumDesktopPages))) }
                    }, Modifier.weight(1f), enabled = navigation.copy(advanced = false) != NavigationPrefs() ||
                        state.prefs.desktop.pageCount != state.minimumDesktopPages)
                }
            }
        }
        if (showAdvanced) AdvancedNavigationDialog(state, onUpdate) { showAdvanced = false }
    }
}

@Composable
private fun ScreenCard(
    screen: Screen, enabled: Boolean, onSetEnabled: (Screen, Boolean) -> Unit, modifier: Modifier
) {
    val icon = when (screen) {
        Screen.DESKTOP -> Icons.Rounded.Widgets
        Screen.HOME -> Icons.Rounded.Home
        Screen.SEARCH -> Icons.Rounded.Search
        Screen.APPS -> Icons.Rounded.Apps
        Screen.FAVORITES -> Icons.Rounded.Favorite
    }
    Box(modifier) {
        Column(Modifier.fillMaxSize().clip(MaterialTheme.shapes.large)
            .background(if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(if (enabled) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Enable ${screen.title}") {
                onSetEnabled(screen, true)
            }).padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(if (enabled) icon else Icons.Rounded.Add, null,
                tint = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(.35f).aspectRatio(1f))
            Spacer(Modifier.height(6.dp))
            Text(screen.title, color = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, maxLines = 2)
        }
        if (enabled && screen != Screen.HOME) {
            Box(Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp)
                .size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.errorContainer)
                .clickable { onSetEnabled(screen, false) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, "Remove ${screen.title}", tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ManagerControl(
    label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier, enabled: Boolean = true
) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f)
    Column(modifier.heightIn(min = 48.dp).clickable(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, color = color, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun AdvancedNavigationDialog(
    state: LauncherState, onUpdate: ((LauncherState) -> LauncherState) -> Unit, onDismiss: () -> Unit
) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Advanced mode") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ToggleSetting("Screen borders", state.prefs.behavior.borders) { enabled ->
                onUpdate { current -> current.copy(prefs = current.prefs.copy(behavior = current.prefs.behavior.copy(borders = enabled))) }
            }
            ToggleSetting("Animations", state.prefs.behavior.animations) { enabled ->
                onUpdate { current -> current.copy(prefs = current.prefs.copy(behavior = current.prefs.behavior.copy(animations = enabled))) }
            }
            val transitions = listOf("Slide", "Fade", "None").map { it to it }
            ChoiceSetting("Horizontal transition", state.prefs.behavior.horizontalTransition, transitions) { transition ->
                onUpdate { current -> current.copy(prefs = current.prefs.copy(behavior = current.prefs.behavior.copy(horizontalTransition = transition))) }
            }
            ChoiceSetting("Vertical transition", state.prefs.behavior.verticalTransition, transitions) { transition ->
                onUpdate { current -> current.copy(prefs = current.prefs.copy(behavior = current.prefs.behavior.copy(verticalTransition = transition))) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Desktop pages", modifier = Modifier.weight(1f))
                IconButton(enabled = state.prefs.desktop.pageCount > state.minimumDesktopPages, onClick = {
                    onUpdate { current -> current.copy(prefs = current.prefs.copy(desktop =
                        current.prefs.desktop.copy(pageCount = (current.prefs.desktop.pageCount - 1).coerceAtLeast(current.minimumDesktopPages)))) }
                }) { Icon(Icons.Rounded.Remove, "Remove desktop page") }
                Text("${state.prefs.desktop.pageCount}")
                IconButton(enabled = state.prefs.desktop.pageCount < 16, onClick = {
                    onUpdate { current -> current.copy(prefs = current.prefs.copy(desktop =
                        current.prefs.desktop.copy(pageCount = (current.prefs.desktop.pageCount + 1).coerceAtMost(16)))) }
                }) { Icon(Icons.Rounded.Add, "Add desktop page") }
            }
            if (state.minimumDesktopPages > 1) Text("Move or remove entries from the last desktop page before removing that page.",
                style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
