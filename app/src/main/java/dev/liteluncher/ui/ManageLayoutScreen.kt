package dev.liteluncher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.liteluncher.data.*
import dev.liteluncher.platform.AppEntry
import dev.liteluncher.settings.SettingsFrame

@Composable
fun ManageLayoutScreen(
    state: LauncherState,
    apps: List<AppEntry>,
    onUpdate: ((LauncherState) -> LauncherState) -> Unit,
    onBack: () -> Unit
) {
    var selectedArea by rememberSaveable { mutableStateOf(LayoutArea.HOME) }
    val area = selectedArea
    val appIndex = remember(apps) { apps.associateBy { it.key } }
    val folders = remember(state.folders) { state.folders.associateBy { "folder:${it.id}" } }
    val container = area.name.lowercase(java.util.Locale.ROOT)
    val shortcuts = remember(state.shortcuts, container) { state.shortcuts.filter { it.container == container }.associateBy { it.layoutKey } }
    val locked = state.layoutLocked(area)
    val (keys, placedCount) = remember(state, area) {
        if (area == LayoutArea.FAVORITES) {
            state.favoriteApps to state.favoriteApps.size
        } else {
            val columns = if (area == LayoutArea.HOME) state.prefs.home.columns else 1
            val rows = if (area == LayoutArea.HOME) state.prefs.home.rows else MAX_LAYOUT_APPS
            val placed = state.workspacePositions(container, columns, rows)
                .sortedWith(compareBy<ItemPosition> { it.row }.thenBy { it.column }).map { it.key }
            val placedKeys = placed.toSet()
            (placed + state.workspaceKeys(container).filterNot { it in placedKeys }) to placed.size
        }
    }
    BackHandler(onBack = onBack)
    SettingsFrame("Manage layout", onBack, pageKey = "layout:$container") {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LayoutArea.entries.forEach { choice ->
                    FilterChip(selected = area == choice, onClick = { selectedArea = choice }, label = { Text(choice.title) })
                }
            }
        }
        if (locked || keys.isEmpty()) item {
            Text(if (locked) "${area.title} is locked" else "No pinned entries", Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        itemsIndexed(keys, key = { _, key -> key }) { index, key ->
            val label = folders[key]?.name?.takeIf { it.isNotBlank() } ?: shortcuts[key]?.label
                ?: state.overrides[key]?.label?.takeIf { it.isNotBlank() } ?: appIndex[key]?.label ?: key.substringBefore('|')
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton(enabled = !locked && index in 1 until placedCount, onClick = {
                    onUpdate { moveWorkspaceEntry(it, area, key, -1) }
                }) { Icon(Icons.Rounded.KeyboardArrowUp, "Move $label up") }
                IconButton(enabled = !locked && index + 1 < placedCount, onClick = {
                    onUpdate { moveWorkspaceEntry(it, area, key, 1) }
                }) { Icon(Icons.Rounded.KeyboardArrowDown, "Move $label down") }
            }
        }
    }
}
