@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.liteluncher.ui

import dev.liteluncher.ui.CompactAlertDialog as AlertDialog

import android.graphics.Bitmap
import android.os.UserManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.liteluncher.data.*
import dev.liteluncher.platform.*
import kotlinx.coroutines.withContext

@Composable
internal fun rememberBackupBitmap(icon: BackupIcon?, repository: AppsRepository): Bitmap? {
    if (icon == null) return null
    val revision by repository.iconRevision.collectAsStateWithLifecycle()
    val cached = repository.imageLoader.cached(icon)
    val bitmap by produceState<Bitmap?>(cached, icon, revision) {
        value = cached
        if (cached != null) return@produceState
        value = withContext(repository.imageLoader.dispatcher) { repository.imageLoader.backup(icon) }
    }
    return bitmap
}

@Composable
internal fun ShortcutTile(shortcut: PinnedShortcut, state: LauncherState, apps: List<AppEntry>, repository: AppsRepository,
    prefs: GridPrefs, actions: WorkspaceActions, modifier: Modifier = Modifier, onLaunch: () -> Unit = {}) {
    val context = LocalContext.current
    val bitmap = rememberBackupBitmap(shortcut.backupIcon, repository)
    val app = remember(apps, shortcut.packageName, shortcut.userSerial) {
        apps.firstOrNull { it.packageName == shortcut.packageName && it.key.substringAfterLast('|').toLongOrNull() == shortcut.userSerial }
    }
    Column(modifier.semantics { contentDescription = shortcut.label }.combinedClickable(onClick = {
        val user = context.getSystemService(UserManager::class.java)?.getUserForSerialNumber(shortcut.userSerial)
        if (user == null) SystemActions.error(context, "This shortcut's profile is unavailable")
        else if (actions.shortcut(NativeShortcut(shortcut.id, shortcut.packageName, shortcut.label, user))) onLaunch()
    }, onLongClick = {
        val locked = when {
            shortcut.container == "dock" -> state.prefs.dock.preventChanges
            shortcut.container.startsWith("folder:") -> state.folderLocked(shortcut.container.substringAfter(':'))
            shortcut.container.startsWith("desktop:") -> state.prefs.desktop.preventChanges
            else -> state.prefs.home.preventChanges
        }
        if (!locked) actions.update { current ->
            val stillLocked = when {
                shortcut.container == "dock" -> current.prefs.dock.preventChanges
                shortcut.container.startsWith("desktop:") -> current.prefs.desktop.preventChanges
                shortcut.container.startsWith("folder:") -> current.folderLocked(shortcut.container.substringAfter(':'))
                else -> current.prefs.home.preventChanges
            }
            if (stillLocked) current else current.copy(shortcuts = current.shortcuts.filterNot { it.layoutKey == shortcut.layoutKey && it.container == shortcut.container })
        }
    }).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        val size = (56 * prefs.iconScale).toInt()
        when {
            bitmap != null -> Image(bitmap.asImageBitmap(), shortcut.label, Modifier.size(size.dp), contentScale = ContentScale.Fit)
            app != null -> AppIcon(app, repository, state, size)
            else -> Icon(Icons.AutoMirrored.Rounded.Shortcut, shortcut.label, Modifier.size(size.dp))
        }
        if (prefs.labels) Text(shortcut.label, modifier = Modifier.padding(top = 5.dp), fontSize = (12 * prefs.textScale).sp,
            maxLines = if (prefs.multiline) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun WorkspaceEntry(key: String, container: String, state: LauncherState, apps: List<AppEntry>, repository: AppsRepository,
    prefs: GridPrefs, badges: Map<String, Int>, actions: WorkspaceActions, modifier: Modifier = Modifier, onLaunch: () -> Unit = {}) {
    val folder = remember(key, state.folders) {
        if (key.startsWith("folder:")) state.folders.find { it.id == key.substringAfter(':') } else null
    }
    val shortcut = remember(key, container, state.shortcuts) { state.shortcuts.find { it.layoutKey == key && it.container == container } }
    val app = remember(key, apps) { apps.find { it.key == key } }
    val area = when (container) { "home" -> LayoutArea.HOME; "dock" -> LayoutArea.DOCK; else -> null }
    val locked = when {
        container.startsWith("desktop:") -> state.prefs.desktop.preventChanges
        container.startsWith("folder:") -> state.folderLocked(container.substringAfter(':'))
        area != null -> state.layoutLocked(area)
        else -> true
    }
    var removal by remember(key, container) { mutableStateOf(false) }
    fun remove() { actions.update { current ->
        val currentLocked = when {
            container.startsWith("desktop:") -> current.prefs.desktop.preventChanges
            container.startsWith("folder:") -> current.folderLocked(container.substringAfter(':'))
            area != null -> current.layoutLocked(area)
            else -> true
        }
        if (currentLocked) current else when {
            container.startsWith("desktop:") -> current.copy(desktopApps = current.desktopApps.mapValues { (page, entries) -> if (container == "desktop:$page") entries - key else entries })
            container.startsWith("folder:") -> current.copy(folders = current.folders.map { if (container == "folder:${it.id}") it.copy(apps = it.apps - key) else it })
            area != null -> removeLayoutApp(current, area, key)
            else -> current
        }
    }; removal = false }
    if (removal) AlertDialog(onDismissRequest = { removal = false }, title = { Text("Remove entry?") }, text = { Text(key) },
        confirmButton = { TextButton(onClick = { remove() }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { removal = false }) { Text("Cancel") } })
    when {
        folder != null -> FolderTile(folder, apps, repository, state, prefs, { actions.folder(folder, container == "dock") },
            { actions.folderActions(folder) }, modifier, container)
        shortcut != null -> ShortcutTile(shortcut, state, apps, repository, prefs, actions, modifier, onLaunch)
        app != null -> AppTile(app, repository, state, prefs, badges[app.badgeKey] ?: 0, { if (actions.launch(app)) onLaunch() },
            {
                when {
                    container == "dock" -> actions.dockMenu(app)
                    container.startsWith("folder:") -> actions.folderMenu(app)
                    else -> actions.menu(app)
                }
            }, modifier,
            draggable = !locked,
            dragArea = area, dragFolderId = container.takeIf { it.startsWith("folder:") }?.substringAfter(':'),
            desktopPage = container.takeIf { it.startsWith("desktop:") }?.substringAfter(':')?.toIntOrNull())
        else -> Column(modifier.combinedClickable(onClick = {}, onLongClick = { removal = !locked }), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Rounded.Apps, "App not installed", Modifier.size(40.dp), tint = Muted)
            if (prefs.labels) Text(key.substringBefore('/'), fontSize = 10.sp, maxLines = 2, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun PositionedWorkspace(container: String, state: LauncherState, apps: List<AppEntry>, repository: AppsRepository,
    prefs: GridPrefs, badges: Map<String, Int>, actions: WorkspaceActions, modifier: Modifier = Modifier, listState: LazyListState? = null) {
    val keys = remember(state, container) { state.workspaceKeys(container) }
    if (prefs.listMode && !container.startsWith("desktop:")) {
        val appsByKey = remember(apps) { apps.associateBy { it.key } }
        LazyColumn(modifier, state = listState ?: rememberLazyListState()) {
            items(keys, key = { it }) { key ->
                val app = appsByKey[key]
                if (app != null) AppListRow(app, repository, state, { actions.launch(app) }, { actions.menu(app) }, prefs,
                    draggable = container == "home" && !state.prefs.home.preventChanges,
                    dragArea = if (container == "home") LayoutArea.HOME else null, badgeCount = badges[app.badgeKey] ?: 0)
                else WorkspaceListEntry(key, container, state, apps, repository, actions)
            }
        }
        return
    }
    val positions = remember(state, container, prefs.columns, prefs.rows) { state.workspacePositions(container, prefs.columns, prefs.rows) }
    val overflow = remember(keys, positions) {
        val placed = positions.mapTo(hashSetOf()) { it.key }
        keys.filterNot { it in placed }
    }
    BoxWithConstraints(modifier) {
        val cellWidth = maxWidth / prefs.columns
        val cellHeight = maxHeight / prefs.rows
        val page = container.takeIf { it.startsWith("desktop:") }?.substringAfter(':')?.toIntOrNull()
        if (page != null && !state.prefs.desktop.preventChanges && LocalAppDrag.current?.active != null) {
            repeat(prefs.rows) { row -> repeat(prefs.columns) { column ->
                Box(Modifier.offset(cellWidth * column, cellHeight * row).width(cellWidth).height(cellHeight)
                    .appDropTarget(AppDropTarget.DesktopCell(page, column, row), 1))
            } }
        }
        positions.forEach { position ->
            key(position.key) {
                WorkspaceEntry(position.key, container, state, apps, repository, prefs, badges, actions,
                    Modifier.offset(x = cellWidth * position.column, y = cellHeight * position.row)
                        .width(cellWidth * position.columns).height(cellHeight * position.rows))
            }
        }
        if (overflow.isNotEmpty()) LazyColumn(Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = 144.dp)
            .background(MaterialTheme.colorScheme.surface)) {
            item { Text("Entries outside the grid", style = MaterialTheme.typography.labelSmall) }
            items(overflow, key = { it }) { key ->
                WorkspaceEntry(key, container, state, apps, repository, prefs.copy(iconScale = .5f, labels = true), badges, actions,
                    Modifier.fillMaxWidth().height(76.dp))
            }
        }
    }
}

@Composable
private fun WorkspaceListEntry(key: String, container: String, state: LauncherState, apps: List<AppEntry>,
    repository: AppsRepository, actions: WorkspaceActions) {
    val context = LocalContext.current
    val folder = state.folders.find { key == "folder:${it.id}" }
    val shortcut = state.shortcuts.find { it.layoutKey == key && it.container == container }
    when {
        folder != null -> {
            val area = if (container == "dock") LayoutArea.DOCK else LayoutArea.HOME
            var iconBounds by remember { mutableStateOf(Rect.Zero) }
            val representative = apps.firstOrNull { it.key in folder.apps } ?: AppEntry("folder:${folder.id}", context.packageName,
                folder.name, android.content.ComponentName(context, dev.liteluncher.MainActivity::class.java), android.os.Process.myUserHandle())
            Row(Modifier.fillMaxWidth().height(72.dp).appDropTarget(AppDropTarget.Folder(folder.id, area = area), 3)
                .appIconGestures(representative, area, !state.folderLocked(folder.id),
                    { actions.folder(folder, container == "dock") }, { actions.folderActions(folder) }, movingFolderId = folder.id,
                    menuBounds = { iconBounds })
                .semantics { contentDescription = folder.name }, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Folder, null, Modifier.size(40.dp).padding(4.dp)
                    .onGloballyPositioned { iconBounds = it.boundsInRoot() }, tint = MaterialTheme.colorScheme.primary)
                Text(folder.name, Modifier.weight(1f).padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        shortcut != null -> {
            val icon = rememberBackupBitmap(shortcut.backupIcon, repository)
            val app = apps.firstOrNull { it.packageName == shortcut.packageName && it.key.substringAfterLast('|').toLongOrNull() == shortcut.userSerial }
            val locked = if (container == "dock") state.prefs.dock.preventChanges else state.prefs.home.preventChanges
            Row(Modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = shortcut.label }.combinedClickable(onClick = {
                val user = app?.user ?: context.getSystemService(UserManager::class.java)?.getUserForSerialNumber(shortcut.userSerial)
                if (user == null) SystemActions.error(context, "This shortcut's profile is unavailable")
                else actions.shortcut(NativeShortcut(shortcut.id, shortcut.packageName, shortcut.label, user))
            }, onLongClick = {
                if (!locked) actions.update { current ->
                    val currentLocked = if (container == "dock") current.prefs.dock.preventChanges else current.prefs.home.preventChanges
                    if (currentLocked) current else current.copy(shortcuts = current.shortcuts.filterNot {
                        it.layoutKey == shortcut.layoutKey && it.container == shortcut.container
                    })
                }
            }), verticalAlignment = Alignment.CenterVertically) {
                when {
                    icon != null -> Image(icon.asImageBitmap(), null, Modifier.size(40.dp), contentScale = ContentScale.Fit)
                    app != null -> AppIcon(app, repository, state, 40)
                    else -> Icon(Icons.AutoMirrored.Rounded.Shortcut, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Text(shortcut.label, Modifier.weight(1f).padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        else -> WorkspaceEntry(key, container, state, apps, repository, state.prefs.home, emptyMap(), actions,
            Modifier.fillMaxWidth().height(72.dp))
    }
}

@Composable
internal fun PendingWidgetTile(item: PortableWidget, controller: WidgetController, modifier: Modifier = Modifier, enabled: Boolean = true, onRemove: () -> Unit) {
    val context = LocalContext.current
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(enabled = enabled) {
        val provider = controller.providers().find { it.provider.flattenToString() == item.provider }
        if (provider == null) SystemActions.error(context, "Install this widget's app before restoring it")
        else controller.add(provider, item.location())
    }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Rounded.Widgets, null, tint = MaterialTheme.colorScheme.primary)
        Text("Restore widget", fontSize = 12.sp)
        Text(item.provider.substringBefore('/'), fontSize = 10.sp, maxLines = 2, textAlign = TextAlign.Center)
        TextButton(onClick = onRemove, enabled = enabled) { Text("Remove") }
    }
}
