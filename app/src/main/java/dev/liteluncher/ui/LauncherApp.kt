@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.liteluncher.ui

import android.app.Activity
import android.app.WallpaperManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.UserManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.border
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.liteluncher.LauncherViewModel
import dev.liteluncher.data.*
import dev.liteluncher.platform.*
import dev.liteluncher.settings.ScreenManagerScreen
import dev.liteluncher.settings.SettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

private data class WorkspacePreview(val from: Screen, val to: Screen, val revision: Long, val progress: Float)

data class WorkspaceActions(
    val launch: (AppEntry) -> Boolean,
    val menu: (AppEntry) -> Unit,
    val navigate: (Screen) -> Unit,
    val settings: () -> Unit,
    val manageScreens: () -> Unit,
    val manageLayout: () -> Unit,
    val widgets: () -> Unit,
    val folder: (FolderItem, Boolean) -> Unit,
    val requestContacts: () -> Unit,
    val update: ((LauncherState) -> LauncherState) -> Unit,
    val dockMenu: (AppEntry) -> Unit = menu,
    val folderMenu: (AppEntry) -> Unit = menu,
    val editFolder: (FolderItem) -> Unit = {},
    val folderActions: (FolderItem) -> Unit = editFolder,
    val shortcut: (NativeShortcut) -> Boolean = { false }
)

private val widgetUndoSaver = Saver<WidgetItem?, ArrayList<Any>>(
    save = { item -> item?.let { arrayListOf(it.id, it.column, it.row, it.columns, it.rows, it.page, it.provider, it.restoreKey) } },
    restore = { saved -> WidgetItem(saved[0] as Int, saved[1] as Int, saved[2] as Int, saved[3] as Int,
        saved[4] as Int, saved[5] as Int, saved[6] as String, saved[7] as String) }
)
private val deletedAppSaver = Saver<Triple<LayoutArea, String, Int>?, ArrayList<Any>>(
    save = { item -> item?.let { arrayListOf(it.first.name, it.second, it.third) } },
    restore = { saved -> Triple(LayoutArea.valueOf(saved[0] as String), saved[1] as String, saved[2] as Int) }
)
private val deletedPositionSaver = Saver<ItemPosition?, ArrayList<Any>>(
    save = { item -> item?.let { arrayListOf(it.key, it.container, it.column, it.row, it.columns, it.rows) } },
    restore = { saved -> ItemPosition(saved[0] as String, saved[1] as String, saved[2] as Int, saved[3] as Int, saved[4] as Int, saved[5] as Int) }
)

@Suppress("DEPRECATION")
@Composable
fun LauncherApp(
    model: LauncherViewModel, widgets: WidgetController, homeSignal: Int, permissionSignal: Int,
    voiceQuery: String, onConsumeVoice: () -> Unit, onVoice: () -> Unit, onContacts: () -> Unit,
    onExport: () -> Unit, onImport: () -> Unit, onDefaultHome: () -> Unit
) {
    val state by model.store.state.collectAsStateWithLifecycle()
    val ready by model.store.ready.collectAsStateWithLifecycle()
    val storageError by model.store.error.collectAsStateWithLifecycle()
    val apps by model.apps.apps.collectAsStateWithLifecycle()
    val badges by LauncherNotificationService.counts.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as Activity
    val view = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val accessibility = LocalAccessibilityManager.current
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (state.prefs.appearance.mode) { ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> systemDark; else -> true }
    val manager = rememberSaveable(saver = ScreenManager.stateSaver) { ScreenManager() }
    var panel by rememberSaveable { mutableStateOf("") }
    var screenManagerReturn by rememberSaveable { mutableStateOf("") }
    var appMenu by remember { mutableStateOf<AppEntry?>(null) }
    var appMenuScreen by remember { mutableStateOf(Screen.HOME) }
    var appMenuFromDock by remember { mutableStateOf(false) }
    var appMenuFolderId by remember { mutableStateOf<String?>(null) }
    var appMenuDesktopPage by remember { mutableIntStateOf(0) }
    var editAppKey by rememberSaveable { mutableStateOf<String?>(null) }
    val editApp = apps.find { it.key == editAppKey }
    var folder by remember { mutableStateOf<FolderItem?>(null) }
    var editingFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingFolder = state.folders.find { it.id == editingFolderId }
    var folderMenu by remember { mutableStateOf<FolderItem?>(null) }
    var folderFromDock by remember { mutableStateOf(false) }
    var emptyMenu by remember { mutableStateOf(false) }
    var widgetPicker by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var usage by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var iconPacks by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    // Deletion snackbar state with Undo
    var snackbarVisible by rememberSaveable { mutableStateOf(false) }
    var snackbarMessage by rememberSaveable { mutableStateOf("Entry deleted") }
    var undoSignal by rememberSaveable { mutableIntStateOf(0) }
    var lastDeletedWidget by rememberSaveable(stateSaver = widgetUndoSaver) { mutableStateOf<WidgetItem?>(null) }
    var lastDeletedAppKey by rememberSaveable(stateSaver = deletedAppSaver) { mutableStateOf<Triple<LayoutArea, String, Int>?>(null) }
    var lastDeletedPosition by rememberSaveable(stateSaver = deletedPositionSaver) { mutableStateOf<ItemPosition?>(null) }
    var undoInProgress by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Multi-page desktop support
    var currentDesktopPage by rememberSaveable { mutableIntStateOf(0) }
    var desktopBounds by remember { mutableStateOf(Rect.Zero) }
    val horizontalScreens = state.prefs.navigation.horizontalScreens()
    val horizontalPaging = state.prefs.behavior.animations && state.prefs.behavior.horizontalTransition == "Slide"
    val pager = rememberPagerState(initialPage = horizontalScreens.indexOf(manager.current).coerceAtLeast(0), pageCount = { horizontalScreens.size })
    val verticalPaging = state.prefs.behavior.animations && state.prefs.behavior.verticalTransition == "Slide" &&
        Screen.FAVORITES in state.prefs.navigation.enabledScreens
    val verticalPager = rememberPagerState(initialPage = if (manager.current == Screen.FAVORITES) 1 else 0, pageCount = { 2 })
    val favoritesListState = rememberLazyListState()
    val homeListState = rememberLazyListState()
    val drawerSavedState = rememberSaveableStateHolder()

    val toast: (String) -> Unit = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    val launch: (AppEntry) -> Boolean = { app ->
        val launched = model.apps.launch(app)
        if (launched) {
            model.store.recordLaunch(app.key)
            query = ""
            folder = null
            if (state.prefs.behavior.returnHome) {
                panel = ""
                keyboard?.hide()
                focusManager.clearFocus(force = true)
                manager.navigate(Screen.HOME, state.prefs.navigation)
            }
        }
        launched
    }
    val navigate: (Screen) -> Unit = { screen ->
        if (screen != Screen.SEARCH) {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
        if (!manager.navigate(screen, state.prefs.navigation)) toast("Enable this screen in Manage screens first")
        folder = null
        folderMenu = null
        editingFolderId = null
    }
    val launchShortcut: (NativeShortcut) -> Boolean = { shortcut ->
        val launched = model.apps.launchShortcut(shortcut)
        if (launched) {
            query = ""
            folder = null
            if (state.prefs.behavior.returnHome) { panel = ""; navigate(Screen.HOME) }
        }
        launched
    }

    fun perform(binding: GestureBinding, navigationDirection: Direction = Direction.UP) {
        when (binding.action) {
            Action.NONE -> Unit
            Action.NAVIGATE -> manager.swipeTarget(navigationDirection, state.prefs.navigation)?.let(navigate)
            Action.HOME -> { panel = ""; query = ""; navigate(Screen.HOME) }
            Action.SEARCH -> navigate(Screen.SEARCH)
            Action.APPS -> navigate(Screen.APPS)
            Action.DESKTOP -> navigate(Screen.DESKTOP)
            Action.FAVORITES -> navigate(Screen.FAVORITES)
            Action.SETTINGS -> panel = "settings"
            Action.SCREEN_MANAGER -> { screenManagerReturn = panel; panel = "screens" }
            Action.WALLPAPER -> SystemActions.wallpaper(activity)
            Action.NOTIFICATIONS -> SystemActions.notifications(context)
            Action.APP -> apps.find { it.key == binding.target }?.let(launch) ?: toast("Choose an available app for this gesture")
            Action.SHORTCUT -> {
                val component = android.content.ComponentName.unflattenFromString(binding.target.substringBeforeLast('|'))
                val serial = binding.target.substringAfterLast('|').toLongOrNull()
                val users = context.getSystemService(UserManager::class.java)
                val user = serial?.let { users?.getUserForSerialNumber(it) }
                if (component == null || user == null) toast("The shortcut is no longer available")
                else launchShortcut(NativeShortcut(binding.shortcutId, component.packageName, "Shortcut", user))
            }
        }
    }

    val actions = WorkspaceActions(
        launch = launch, menu = { appMenuScreen = manager.current; appMenuDesktopPage = currentDesktopPage; appMenuFromDock = false; appMenuFolderId = null; appMenu = it }, navigate = navigate, settings = { panel = "settings" },
        manageScreens = { screenManagerReturn = panel; panel = "screens" }, manageLayout = { panel = "layout" }, widgets = {
            if (Screen.DESKTOP !in state.prefs.navigation.enabledScreens) toast("Enable Desktop in Manage screens first")
            else if (state.prefs.desktop.preventChanges) toast("Desktop is locked")
            else { navigate(Screen.DESKTOP); widgetPicker = true }
        },
        folder = { item, dock -> folder = item; folderFromDock = dock }, requestContacts = onContacts, update = model.store::update,
        dockMenu = { appMenuFromDock = true; appMenuFolderId = null; appMenuScreen = manager.current; appMenu = it },
        folderMenu = { appMenuFromDock = false; appMenuFolderId = folder?.id; appMenuScreen = manager.current; appMenu = it },
        editFolder = { editingFolderId = it.id },
        folderActions = { folderMenu = it }, shortcut = launchShortcut
    )

    fun finishWidgetRemoval() {
        lastDeletedWidget?.let { deleted ->
            model.viewModelScope.launch {
                model.store.updateAndAwait { it }.onSuccess { committed ->
                    if (committed.widgets.any { it.id == deleted.id }) widgets.cancelRemoval(deleted.id)
                    else widgets.remove(deleted.id)
                }
            }
        }
        lastDeletedWidget = null
    }
    val removeEntry: (String, LayoutArea) -> Unit = { key, area ->
        if (state.layoutLocked(area)) toast("${area.title} is locked") else {
            lastDeletedAppKey = Triple(area, key, state.layoutApps(area).indexOf(key))
            lastDeletedPosition = if (area == LayoutArea.FAVORITES) null else state.workspacePositions(
                if (area == LayoutArea.HOME) "home" else "dock", if (area == LayoutArea.HOME) state.prefs.home.columns else 1,
                if (area == LayoutArea.HOME) state.prefs.home.rows else MAX_LAYOUT_APPS).find { it.key == key }
            finishWidgetRemoval()
            model.store.update { removeLayoutApp(it, area, key) }
            snackbarMessage = "Entry removed"
            snackbarVisible = true
            undoSignal++
        }
    }
    val undoRemoval: () -> Unit = undo@{
        if (undoInProgress) return@undo
        val deletedWidget = lastDeletedWidget
        val removedApp = lastDeletedAppKey
        val position = lastDeletedPosition
        val removalSignal = undoSignal
        undoInProgress = true
        scope.launch {
            try {
                model.store.updateAndAwait { current ->
                    when {
                        deletedWidget != null -> {
                            if (current.widgets.any { it.id == deletedWidget.id }) return@updateAndAwait current
                            require(!current.prefs.desktop.preventChanges) { "Desktop is locked" }
                            require(current.widgets.size < MAX_SAVED_WIDGETS) { "The widget limit has been reached" }
                            val columns = current.prefs.desktop.columns
                            val rows = current.prefs.desktop.rows
                            val blocked = current.desktopObstacles().filter { it.page == deletedWidget.page }
                            val visible = WidgetGrid.arrange(current.widgets.filter { it.page == deletedWidget.page }, columns, rows, blocked).placed
                            require(deletedWidget.page in 0 until current.prefs.desktop.pageCount &&
                                WidgetGrid.fits(deletedWidget, visible + blocked, columns, rows)) {
                                "Free the widget's original space before undoing"
                            }
                            current.copy(widgets = current.widgets + deletedWidget)
                        }
                        removedApp != null -> {
                            val result = restoreLayoutApp(current, removedApp.first, removedApp.second, removedApp.third, position)
                            require(result.error == null) { result.error.orEmpty() }
                            result.state
                        }
                        else -> current
                    }
                }.onSuccess {
                    deletedWidget?.let { widgets.cancelRemoval(it.id) }
                    if (undoSignal == removalSignal) {
                        lastDeletedWidget = null
                        lastDeletedAppKey = null
                        snackbarVisible = false
                    }
                }.onFailure { toast(it.message ?: "The entry could not be restored") }
            } finally { undoInProgress = false }
        }
    }
    val onAppDrop: (DraggedApp, AppDropTarget) -> Unit = { item, target ->
        fun place(current: LauncherState): LayoutEditResult {
            if (item.movingFolderId != null) return applyFolderDrop(current, item.movingFolderId, item.source, target, item.desktopPage)
            if (item.desktopPage != null && current.prefs.desktop.preventChanges) return LayoutEditResult(current, "Desktop is locked")
            if (target is AppDropTarget.Area) {
                if (target.area == LayoutArea.DOCK && !current.prefs.dock.enabled && item.source != LayoutArea.DOCK)
                    return LayoutEditResult(current, "Enable Dock in Settings before dropping apps there")
                if (target.area == LayoutArea.FAVORITES && Screen.FAVORITES !in current.prefs.navigation.enabledScreens && item.source != LayoutArea.FAVORITES)
                    return LayoutEditResult(current, "Enable the Favorites screen before dropping apps there")
            }
            val result = if (target == AppDropTarget.Remove && item.desktopPage != null) LayoutEditResult(current)
                else applyAppDrop(current, item.app.key, item.source, target, item.folderId)
            val keepDesktop = target is AppDropTarget.Area && target.area == LayoutArea.FAVORITES ||
                target is AppDropTarget.DesktopCell && target.page == item.desktopPage
            return if (result.error != null || item.desktopPage == null || keepDesktop) result else result.copy(state = result.state.copy(
                desktopApps = result.state.desktopApps.mapValues { (page, keys) -> if (page == item.desktopPage) keys - item.app.key else keys },
                positions = result.state.positions.filterNot { it.container == "desktop:${item.desktopPage}" && it.key == item.app.key }
            ))
        }
        val result = place(state)
        when {
            item.movingFolderId == null && apps.none { it.key == item.app.key } -> toast("This app is no longer available")
            result.error != null -> toast(result.error)
            target == AppDropTarget.Remove && item.source != null && item.movingFolderId == null -> removeEntry(item.app.key, item.source)
            else -> {
                    scope.launch {
                        model.store.updateAndAwait { current ->
                            val queued = place(current)
                            require(queued.error == null) { queued.error.orEmpty() }
                            queued.state
                        }.onSuccess {
                            val targetArea = when (target) {
                                is AppDropTarget.Area -> target.area
                                is AppDropTarget.CreateFolder -> target.area
                                is AppDropTarget.Folder -> target.area ?: if (target.desktopPage == null &&
                                    target.id !in state.dockFolders) LayoutArea.HOME else null
                                AppDropTarget.Remove -> null
                                is AppDropTarget.DesktopCell -> null
                            }
                            if (item.source == null && panel.isEmpty() && targetArea != null &&
                                (target !is AppDropTarget.Folder || target.id != item.folderId)) {
                                keyboard?.hide()
                                when (targetArea) {
                                    LayoutArea.HOME, LayoutArea.DOCK -> navigate(Screen.HOME)
                                    LayoutArea.FAVORITES -> navigate(Screen.FAVORITES)
                                }
                            }
                        }.onFailure { toast(it.message ?: "The entry could not be moved") }
                    }
                }
            }
        }
    val latestDrop by rememberUpdatedState(onAppDrop)
    val startAppDrag by rememberUpdatedState<() -> Unit> {
        appMenu = null
        folderMenu = null
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        if (manager.current == Screen.APPS || manager.current == Screen.SEARCH) navigate(Screen.HOME)
    }
    val drag = remember { AppDragController(onDragStart = { startAppDrag() }) { item, target -> latestDrop(item, target) } }
    var previousPanel by remember { mutableStateOf(panel) }
    LaunchedEffect(panel) {
        if (drag.active == null) drag.cancel()
        if (previousPanel.isNotEmpty() && panel.isEmpty() && state.prefs.behavior.returnHome) navigate(Screen.HOME)
        previousPanel = panel
    }

    LaunchedEffect(ready, apps) {
        if (ready && apps.isNotEmpty() && !state.initialized) model.store.update { current ->
            if (current.initialized) current else {
                val preferred = listOf("phone", "message", "chrome", "camera", "photos", "calendar", "music", "mail")
                val curated = preferred.mapNotNull { word -> apps.firstOrNull { it.label.contains(word, true) || it.packageName.contains(word, true) } }.distinctBy { it.key }
                val selected = (curated + apps).distinctBy { it.key }
                current.copy(initialized = true, homeApps = selected.take(current.prefs.home.columns * current.prefs.home.rows).map { it.key }, dockApps = curated.take(5).map { it.key })
            }
        }
    }
    LaunchedEffect(widgets) {
        model.store.snapshotLoaded.first { it }
        val activeIds = model.store.state.value.widgets.mapTo(mutableSetOf()) { it.id }
        widgets.finishRemovals(activeIds, lastDeletedWidget?.id?.takeIf { snackbarVisible })
        widgets.finishAdditions(activeIds)
    }
    val needsUsage = panel.isEmpty() && manager.current == Screen.FAVORITES && state.prefs.favorites.byUsage
    LaunchedEffect(permissionSignal, apps, needsUsage) {
        if (needsUsage) usage = withContext(Dispatchers.IO) { model.apps.usage() }
    }
    val needsIconPacks = panel == "settings"
    val iconRevision by model.apps.iconRevision.collectAsStateWithLifecycle()
    LaunchedEffect(permissionSignal, iconRevision, needsIconPacks) {
        if (needsIconPacks) iconPacks = withContext(Dispatchers.IO) { model.apps.iconPacks() }
    }
    LaunchedEffect(homeSignal) {
        if (homeSignal > 0) {
            val runHomeGesture = manager.current == Screen.HOME && panel.isEmpty() && appMenu == null && editApp == null &&
                folder == null && !emptyMenu && !widgetPicker && folderMenu == null && editingFolder == null &&
                !drag.isHolding && !pager.isScrollInProgress && !verticalPager.isScrollInProgress
            drag.cancel()
            panel = ""; appMenu = null; editAppKey = null; folder = null; emptyMenu = false; widgetPicker = false
            folderMenu = null; editingFolderId = null
            query = ""
            navigate(Screen.HOME)
            val binding = state.prefs.gestures[Gesture.HOME]
            if (runHomeGesture && binding != null && binding.action != Action.HOME) perform(binding)
        }
    }
    LaunchedEffect(voiceQuery) {
        if (voiceQuery.isNotBlank()) { query = voiceQuery; navigate(Screen.SEARCH); onConsumeVoice() }
    }
    LaunchedEffect(state.prefs.navigation.enabledScreens) {
        if (manager.current !in state.prefs.navigation.enabledScreens) navigate(Screen.HOME)
    }
    LaunchedEffect(ready, state.prefs.desktop.pageCount) {
        if (ready) currentDesktopPage = currentDesktopPage.coerceIn(0, state.prefs.desktop.pageCount.coerceAtLeast(1) - 1)
    }
    // Auto-dismiss deletion snackbar after 4 seconds
    LaunchedEffect(snackbarVisible, undoSignal, undoInProgress) {
        if (snackbarVisible && !undoInProgress) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(4000L, containsText = true, containsControls = true) ?: 4000L)
            finishWidgetRemoval()
            lastDeletedAppKey = null
            snackbarVisible = false
        }
    }

    val desktopObstacles = remember(state.desktopApps, state.shortcuts, state.positions, state.pendingWidgets, state.prefs.desktop) {
        state.desktopObstacles()
    }
    val pageObstacles = remember(desktopObstacles, currentDesktopPage) { desktopObstacles.filter { it.page == currentDesktopPage } }
    LaunchedEffect(widgets, ready, state.prefs.desktop, state.widgets, currentDesktopPage, desktopObstacles) {
        if (ready) widgets.updateLayout(state.prefs.desktop, state.widgets, currentDesktopPage, desktopObstacles)
    }
    val shortcutRevision by model.apps.shortcutRevision.collectAsStateWithLifecycle()
    val snapshotLoaded by model.store.snapshotLoaded.collectAsStateWithLifecycle()
    LaunchedEffect(snapshotLoaded, state.shortcuts, state.prefs.gestures, permissionSignal, shortcutRevision) {
        if (snapshotLoaded) {
            val current = model.store.state.value
            val gesturePins = current.prefs.gestures.values.mapNotNull { binding ->
                val component = android.content.ComponentName.unflattenFromString(binding.target.substringBeforeLast('|'))
                val serial = binding.target.substringAfterLast('|').toLongOrNull()
                val shortcutId = binding.shortcutId.takeIf { binding.action == Action.SHORTCUT && it.isNotBlank() }
                if (component == null || serial == null || shortcutId == null) null
                else PinnedShortcut(shortcutId, component.packageName, "Gesture shortcut", serial)
            }
            model.apps.syncShortcutPins(current.shortcuts + gesturePins)
        }
    }
    var previousIconUris by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(ready, state.overrides, state.folders) {
        if (ready) {
            val used = state.overrides.values.map { it.iconUri }.toSet() + state.folders.map { it.iconUri }
            val obsolete = previousIconUris - used
            previousIconUris = used
            withContext(Dispatchers.IO) {
                obsolete.filter { it.startsWith("content://") }.forEach { uri ->
                    runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                }
            }
        }
    }
    LaunchedEffect(activity, view, state.prefs.appearance, darkTheme, state.prefs.behavior.showStatusBar) {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val appearance = state.prefs.appearance
        controller.isAppearanceLightStatusBars = when (appearance.statusIcons) { "Always dark" -> true; "Always light" -> false; else -> !darkTheme }
        controller.isAppearanceLightNavigationBars = when (appearance.navigationIcons) { "Always dark" -> true; "Always light" -> false; else -> !darkTheme }
        activity.window.statusBarColor = android.graphics.Color.TRANSPARENT
        activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = !appearance.customBarColor
        }
        if (state.prefs.behavior.showStatusBar) controller.show(WindowInsetsCompat.Type.statusBars())
        else controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
    // Tablet-only rotation restriction: Phone locked to portrait; tablets allowed to rotate
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    LaunchedEffect(activity, state.prefs.behavior.lockRotation, isTablet) {
        val requested = if (state.prefs.behavior.lockRotation && !isTablet) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (activity.requestedOrientation != requested) activity.requestedOrientation = requested
    }
    // Observe swipe frames in the effect, without recomposing the launcher for each offset.
    val wallpaperOffsets by rememberUpdatedState {
        val behavior = state.prefs.behavior
        if (behavior.wallpaperScroll == "Off") {
            (when (behavior.wallpaperAlignment) { "Left" -> 0f; "Right" -> 1f; else -> .5f }) to .5f
        } else {
            val horizontalPosition = if (horizontalPaging && manager.current in horizontalScreens) {
                pager.currentPage + pager.currentPageOffsetFraction
            } else {
                val index = horizontalScreens.indexOf(manager.current)
                (if (index >= 0) index else horizontalScreens.indexOf(Screen.HOME)).toFloat()
            }
            val progress = when {
                manager.current == Screen.DESKTOP && state.prefs.desktop.pageCount > 1 ->
                    currentDesktopPage.toFloat() / (state.prefs.desktop.pageCount - 1)
                horizontalScreens.size <= 1 -> .5f
                else -> horizontalPosition.coerceIn(0f, (horizontalScreens.size - 1).toFloat()) / (horizontalScreens.size - 1)
            }
            val verticalProgress = if (verticalPaging && manager.current != Screen.SEARCH)
                (verticalPager.currentPage + verticalPager.currentPageOffsetFraction).coerceIn(0f, 1f)
            else manager.current.y.toFloat()
            progress to if (behavior.wallpaperScroll == "Horizontal") .5f else (.5f + verticalProgress * .5f)
        }
    }
    val wallpaperManager = remember(context) { WallpaperManager.getInstance(context) }
    DisposableEffect(view, wallpaperManager, permissionSignal) {
        var offsetJob: Job? = null
        fun updateOffsets() {
            offsetJob?.cancel()
            offsetJob = scope.launch {
                snapshotFlow { wallpaperOffsets() }.conflate().collect { (x, y) ->
                    val token = view.windowToken ?: return@collect
                    // A slow wallpaper service must not block input or queue stale offsets.
                    withContext(Dispatchers.IO) {
                        runCatching { wallpaperManager.setWallpaperOffsets(token, x, y) }
                    }
                }
            }
        }
        val listener = object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: android.view.View) = updateOffsets()
            override fun onViewDetachedFromWindow(view: android.view.View) { offsetJob?.cancel() }
        }
        view.addOnAttachStateChangeListener(listener)
        if (view.isAttachedToWindow) updateOffsets()
        onDispose {
            offsetJob?.cancel()
            view.removeOnAttachStateChangeListener(listener)
        }
    }

    BackHandler(enabled = panel.isNotEmpty() || manager.current != Screen.HOME || folder != null) {
        when { folder != null -> folder = null; panel.isNotEmpty() -> panel = ""; else -> { query = ""; navigate(Screen.HOME) } }
    }
    BackHandler(enabled = drag.active != null) { drag.cancel() }


    LauncherTheme(state.prefs.appearance) {
        val launcherSurface = state.prefs.appearance.launcher
        val baseScheme = MaterialTheme.colorScheme
        val foreground = if (state.prefs.appearance.darkTexts) Ink
            else if (launcherSurface == SurfaceTheme.GLASS) baseScheme.onBackground else surfaceContent(launcherSurface)
        val workspaceScheme = baseScheme.copy(onBackground = foreground, onSurface = foreground,
            onSurfaceVariant = foreground.copy(alpha = .65f), surface = when (launcherSurface) {
                SurfaceTheme.LIGHT -> Color(0xFFE6E6E6)
                SurfaceTheme.ACCENT -> baseScheme.primary.copy(alpha = .75f)
                else -> baseScheme.surface
            })

        val searching = manager.current == Screen.SEARCH
        val searchMotion = remember { SeekableTransitionState(searching) }
        val searchTransition = rememberTransition(searchMotion, label = "Search workspace")
        val workspaceAlpha by searchTransition.animateFloat(transitionSpec = { tween(160) }, label = "Workspace behind search") {
            if (it) 0f else 1f
        }
        LaunchedEffect(panel, ready, searching) {
            if (panel.isNotEmpty() || !ready) searchMotion.snapTo(searching)
        }

        MaterialTheme(colorScheme = workspaceScheme) {
        CompositionLocalProvider(LocalContentColor provides foreground, LocalAppDrag provides drag) {
            Box(Modifier.fillMaxSize().systemBarBackground(state.prefs.appearance).appDragInput(drag)) {
                if (launcherSurface != SurfaceTheme.GLASS && panel != "screens" && panel != "layout") Box(Modifier.fillMaxSize().background(surfaceColor(launcherSurface, MaterialTheme.colorScheme.primary)))
                val appearance = state.prefs.appearance
                val dimColor = when (appearance.dimMode) {
                    "Off" -> Color.Transparent
                    "Custom" -> parseColor(appearance.backgroundColor).let { it.copy(alpha = it.alpha * appearance.dim) }
                    else -> Color.Black.copy(alpha = appearance.dim)
                }
                Box(Modifier.fillMaxSize().background(dimColor).drawBehind {
                    val alpha = when {
                        panel == "screens" || panel == "layout" -> .35f
                        panel.isEmpty() && drag.active == null -> .35f * (1f - workspaceAlpha)
                        else -> 0f
                    }
                    if (alpha > 0f) drawRect(Color.Black.copy(alpha = alpha))
                })

                if (!ready) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else if (panel == "screens" || panel == "layout") {
                    MaterialTheme(colorScheme = baseScheme) {
                        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                            if (panel == "layout") ManageLayoutScreen(state, apps, model.store::update, { panel = "" })
                            else ScreenManagerScreen(state, model.store::update, { panel = screenManagerReturn })
                        }
                    }
                } else if (panel.isNotEmpty()) {
                    MaterialTheme(colorScheme = baseScheme) {
                    CompositionLocalProvider(LocalContentColor provides baseScheme.onSurface) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                            when (panel) {
                                "settings" -> Column(Modifier.fillMaxSize()) {
                                    if (storageError != null) Text(storageError!!, color = MaterialTheme.colorScheme.error, fontSize = 11.sp,
                                        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(12.dp))
                                    SettingsScreen(state, apps, iconPacks, model.store::update, { panel = "" }, { screenManagerReturn = "settings"; panel = "screens" }, onExport, onImport,
                                        onDefaultHome, { SystemActions.notificationAccess(context) }, { SystemActions.usageAccess(context) }, onContacts)
                                }
                            }
                        }
                    }
                    }
                    }
                } else {
                    val navigationRevision = manager.navigationRevision
                    var completedNavigation by remember { mutableStateOf<Pair<Long, List<Screen>>?>(null) }
                    var completedVerticalNavigation by remember { mutableStateOf<Long?>(null) }
                    var workspacePointerCount by remember { mutableIntStateOf(0) }
                    var workspacePreview by remember { mutableStateOf<WorkspacePreview?>(null) }
                    var previewingBack by remember { mutableStateOf(false) }
                    var dockScrollTouch by remember { mutableStateOf(false) }
                    val onDockScrollTouch: (Boolean) -> Unit = { dockScrollTouch = it }
                    var pageIndicatorsVisible by remember { mutableStateOf(true) }
                    LaunchedEffect(pager.isScrollInProgress, navigationRevision, manager.current) {
                        pageIndicatorsVisible = true
                        if (!pager.isScrollInProgress) {
                            delay(500)
                            pageIndicatorsVisible = false
                        }
                    }
                    LaunchedEffect(navigationRevision, horizontalScreens, horizontalPaging, verticalPaging) {
                        completedNavigation = null
                        if (!horizontalPaging) return@LaunchedEffect
                        try {
                            val target = horizontalScreens.indexOf(if (manager.current == Screen.SEARCH || verticalPaging && manager.current == Screen.FAVORITES) Screen.HOME else manager.current)
                            if (target >= 0 && (pager.isScrollInProgress || pager.currentPage != target || pager.currentPageOffsetFraction != 0f)) {
                                pager.stopScroll(MutatePriority.PreventUserInput)
                                if (manager.current != Screen.SEARCH && manager.current != Screen.FAVORITES && drag.active == null && state.prefs.behavior.animations && state.prefs.behavior.horizontalTransition == "Slide") pager.animateScrollToPage(target)
                                else pager.scrollToPage(target)
                            }
                        } finally {
                            // A finger can interrupt the animation without creating a new navigation request.
                            if (manager.navigationRevision == navigationRevision) completedNavigation = navigationRevision to horizontalScreens
                        }
                    }
                    LaunchedEffect(pager, horizontalScreens, horizontalPaging) {
                        snapshotFlow {
                            if (horizontalPaging && !pager.isScrollInProgress && completedNavigation == (manager.navigationRevision to horizontalScreens) && manager.current in horizontalScreens)
                                horizontalScreens.getOrNull(pager.settledPage) else null
                        }.filterNotNull().collect { screen ->
                            if (screen != manager.current) {
                                manager.onPageSettled(screen, state.prefs.navigation)
                                folder = null
                            }
                        }
                    }
                    LaunchedEffect(navigationRevision, verticalPaging) {
                        completedVerticalNavigation = null
                        if (!verticalPaging) return@LaunchedEffect
                        try {
                            val target = if (manager.current == Screen.FAVORITES) 1 else 0
                            if (verticalPager.isScrollInProgress || verticalPager.currentPage != target || verticalPager.currentPageOffsetFraction != 0f) {
                                verticalPager.stopScroll(MutatePriority.PreventUserInput)
                                if (manager.current != Screen.SEARCH && drag.active == null) verticalPager.animateScrollToPage(target)
                                else verticalPager.scrollToPage(target)
                            }
                        } finally {
                            if (manager.navigationRevision == navigationRevision) completedVerticalNavigation = navigationRevision
                        }
                    }
                    LaunchedEffect(verticalPager, verticalPaging) {
                        snapshotFlow {
                            if (verticalPaging && !verticalPager.isScrollInProgress && completedVerticalNavigation == manager.navigationRevision &&
                                (manager.current == Screen.HOME || manager.current == Screen.FAVORITES))
                                if (verticalPager.settledPage == 1) Screen.FAVORITES else Screen.HOME
                            else null
                        }.filterNotNull().collect { screen ->
                            if (screen != manager.current) {
                                manager.onPageSettled(screen, state.prefs.navigation)
                                folder = null
                            }
                        }
                    }
                    val swipeWithPager = state.prefs.navigation.fingers == 1 && !state.prefs.navigation.infinite && horizontalPaging &&
                        listOf(Gesture.SWIPE_LEFT, Gesture.SWIPE_RIGHT).all {
                            state.prefs.gestures[it]?.action == Action.NAVIGATE
                        }
                    val swipeWithVerticalPager = state.prefs.navigation.fingers == 1 && !state.prefs.navigation.infinite && verticalPaging &&
                        listOf(Gesture.SWIPE_UP, Gesture.SWIPE_DOWN).all {
                            state.prefs.gestures[it]?.action == Action.NAVIGATE
                        }
                    BackHandler(enabled = !previewingBack && drag.active == null && folder == null && (horizontalPaging && pager.isScrollInProgress && manager.current in horizontalScreens ||
                        verticalPaging && verticalPager.isScrollInProgress)) {
                        navigate(Screen.HOME)
                    }
                    val behavior = state.prefs.behavior
                    val backSource = manager.current
                    val backStyle = if (backSource.y == 0) behavior.horizontalTransition else behavior.verticalTransition
                    PredictiveBackHandler(enabled = backSource != Screen.HOME && folder == null && drag.active == null &&
                        behavior.animations && backStyle != "None" && (previewingBack || !pager.isScrollInProgress && !verticalPager.isScrollInProgress)) { events ->
                        val source = manager.current
                        val revision = manager.navigationRevision
                        previewingBack = true
                        try {
                            val previewPager = when {
                                horizontalPaging && source in horizontalScreens -> pager
                                verticalPaging && source == Screen.FAVORITES -> verticalPager
                                else -> null
                            }
                            if (previewPager == null) {
                                events.collect { event -> workspacePreview = WorkspacePreview(source, Screen.HOME, revision, event.progress) }
                                if (manager.current == source && manager.navigationRevision == revision) {
                                    query = ""
                                    navigate(Screen.HOME)
                                }
                            } else {
                                val destination = if (previewPager === pager) horizontalScreens.indexOf(Screen.HOME) else 0
                                val pages = destination - previewPager.currentPage
                                val pageSize = previewPager.layoutInfo.pageSize + previewPager.layoutInfo.pageSpacing
                                previewPager.scroll(MutatePriority.PreventUserInput) {
                                    var traveled = 0f
                                    try {
                                        events.collect { event ->
                                            traveled += scrollBy(pages * pageSize * event.progress - traveled)
                                        }
                                        if (manager.current == source && manager.navigationRevision == revision) {
                                            query = ""
                                            navigate(Screen.HOME)
                                        }
                                    } finally {
                                        // Prevent an interrupted back gesture from settling on another page.
                                        if (manager.navigationRevision == revision) scrollBy(-traveled)
                                    }
                                }
                            }
                        } finally {
                            workspacePreview = null
                            previewingBack = false
                        }
                    }
                    fun swipeBinding(direction: Direction, fingers: Int): GestureBinding {
                        val gesture = when (direction) {
                            Direction.UP -> if (fingers == 2) Gesture.TWO_UP else Gesture.SWIPE_UP
                            Direction.DOWN -> if (fingers == 2) Gesture.TWO_DOWN else Gesture.SWIPE_DOWN
                            Direction.LEFT -> if (fingers == 2) Gesture.TWO_LEFT else Gesture.SWIPE_LEFT
                            Direction.RIGHT -> if (fingers == 2) Gesture.TWO_RIGHT else Gesture.SWIPE_RIGHT
                        }
                        return state.prefs.gestures[gesture] ?: GestureBinding()
                    }
                    fun canHandleSwipe(direction: Direction, fingers: Int): Boolean {
                        if (previewingBack || drag.active != null || folder != null) return false
                        return when (swipeBinding(direction, fingers).action) {
                            Action.NONE -> false
                            Action.NAVIGATE -> {
                                val target = manager.swipeTarget(direction, state.prefs.navigation)
                                fingers >= state.prefs.navigation.fingers && target != null && (fingers != 1 || when (direction) {
                                    Direction.LEFT, Direction.RIGHT -> !swipeWithPager
                                    Direction.UP -> !swipeWithVerticalPager || manager.current != Screen.HOME
                                    Direction.DOWN -> !swipeWithVerticalPager || manager.current != Screen.FAVORITES
                                })
                            }
                            else -> true
                        }
                    }
                    val gestureModifier = Modifier.launcherGestures(
                        manager = manager,
                        canSwipe = ::canHandleSwipe,
                        interceptVerticalSwipe = { direction ->
                            !dockScrollTouch && canHandleSwipe(direction, 1) && when (manager.current) {
                                Screen.HOME -> when {
                                    state.prefs.home.listMode -> if (direction == Direction.DOWN)
                                        !homeListState.canScrollBackward else !homeListState.canScrollForward
                                    else -> swipeWithVerticalPager && direction == Direction.DOWN
                                }
                                Screen.FAVORITES -> direction == Direction.DOWN && !favoritesListState.canScrollBackward
                                else -> false
                            }
                        },
                        onPointerCountChange = { count ->
                            if (count >= 2 && workspacePointerCount < 2 &&
                                (swipeWithPager && manager.current in horizontalScreens && pager.isScrollInProgress ||
                                    swipeWithVerticalPager && (manager.current == Screen.HOME || manager.current == Screen.FAVORITES) &&
                                    verticalPager.isScrollInProgress)) {
                                manager.navigate(manager.current, state.prefs.navigation)
                            }
                            workspacePointerCount = count
                        },
                        onSwipeProgress = { direction, progress ->
                            if (!previewingBack) {
                                val from = manager.current
                                val to = direction?.takeIf { behavior.animations && canHandleSwipe(it, 1) &&
                                    swipeBinding(it, 1).action == Action.NAVIGATE }?.let { manager.swipeTarget(it, state.prefs.navigation) }
                                val style = if (direction == Direction.LEFT || direction == Direction.RIGHT) behavior.horizontalTransition
                                    else behavior.verticalTransition
                                workspacePreview = if (to != null && style != "None") WorkspacePreview(from, to, manager.navigationRevision, progress) else null
                            }
                        },
                        onSwipe = { direction, fingers -> perform(swipeBinding(direction, fingers), direction) },
                        onPinch = { inward ->
                            if (!previewingBack && drag.active == null && folder == null) perform(
                                state.prefs.gestures[if (inward) Gesture.PINCH_IN else Gesture.PINCH_OUT] ?: GestureBinding(),
                                if (inward) Direction.UP else Direction.DOWN
                            )
                        }
                    )

                    val previewTarget by remember {
                        derivedStateOf {
                            workspacePreview?.takeIf { it.from == manager.current && it.revision == manager.navigationRevision &&
                                drag.active == null && folder == null }?.to
                        }
                    }
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)).then(gestureModifier)) {
                        val renderPage: @Composable (Screen) -> Unit = { screen ->
                            // Clip each workspace page while it moves through the pager.
                            Box(Modifier.fillMaxSize().graphicsLayer { clip = true }
                                .then(if (previewTarget == screen) Modifier.clearAndSetSemantics {} else Modifier)
                                .then(if (screen == Screen.SEARCH || screen == Screen.FAVORITES) Modifier.navigationBarsPadding() else Modifier)
                                .then(if (state.prefs.behavior.borders && (pager.isScrollInProgress || screen != manager.current)) Modifier.border(1.dp, MaterialTheme.colorScheme.outline) else Modifier)) {
                                when (screen) {
                                    Screen.HOME -> HomeScreen(
                                        state = state,
                                        apps = apps,
                                        repository = model.apps,
                                        badges = badges,
                                        actions = actions,
                                        onEmpty = { emptyMenu = true },
                                        onDoubleTap = state.prefs.gestures[Gesture.DOUBLE_TAP]?.takeIf { it.action != Action.NONE }
                                            ?.let { binding -> { perform(binding) } },
                                        listState = homeListState,
                                        onVoice = onVoice,
                                        showDock = !horizontalPaging,
                                        onDockScrollTouch = onDockScrollTouch
                                    )
                                    Screen.APPS -> drawerSavedState.SaveableStateProvider(Screen.APPS.name) {
                                        AppDrawer(state, apps, model.apps, badges, actions, onVoice, active = manager.current == Screen.APPS)
                                    }
                                    Screen.SEARCH -> SearchScreen(
                                        state = state,
                                        apps = apps,
                                        repository = model.apps,
                                        badges = badges,
                                        permissionSignal = permissionSignal,
                                        query = query,
                                        onQuery = { query = it },
                                        onVoice = onVoice,
                                        actions = actions,
                                        active = manager.current == Screen.SEARCH
                                    )
                                    Screen.FAVORITES -> FavoritesScreen(
                                        state = state,
                                        apps = apps,
                                        repository = model.apps,
                                        badges = badges,
                                        usage = usage,
                                        permissionSignal = permissionSignal,
                                        actions = actions,
                                        onVoice = onVoice,
                                        listState = favoritesListState
                                    )
                                    Screen.DESKTOP -> Box(Modifier.fillMaxSize().combinedClickable(onClick = {}, onLongClick = actions.widgets)) {
                                        val pageWidgets = state.widgets.filter { it.page == currentDesktopPage }
                                        val desktopPrefs = state.prefs.desktop
                                        val pagePlaceholders = remember(state.pendingWidgets, currentDesktopPage, desktopPrefs.columns, desktopPrefs.rows) {
                                            state.pendingWidgets.filter { it.page == currentDesktopPage }.partition {
                                                WidgetGrid.fits(it.location(), emptyList(), desktopPrefs.columns, desktopPrefs.rows)
                                            }
                                        }
                                        val removePlaceholder: (PortableWidget) -> Unit = { item ->
                                            model.store.update { current ->
                                                if (current.prefs.desktop.preventChanges) current
                                                else current.copy(pendingWidgets = current.pendingWidgets.filterNot { it.key == item.key })
                                            }
                                        }
                                        val unplaced: (@Composable ColumnScope.() -> Unit)? = if (pagePlaceholders.second.isEmpty()) null else {
                                            {
                                                for (item in pagePlaceholders.second) key(item.key) {
                                                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        Text(item.provider.substringBefore('/'), Modifier.weight(1f), maxLines = 1)
                                                        TextButton(enabled = !desktopPrefs.preventChanges, onClick = { removePlaceholder(item) }) {
                                                            Text("Remove")
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        val searchPrefs = state.prefs.search
                                        val desktopSearch = Screen.DESKTOP in searchPrefs.barScreens && Screen.SEARCH in state.prefs.navigation.enabledScreens
                                        val bottomSearch = desktopSearch && searchPrefs.barAtBottom
                                        val desktopSearchBar: @Composable () -> Unit = {
                                            Box((if (bottomSearch) Modifier.navigationBarsPadding() else Modifier).padding(horizontal = 8.dp, vertical = 8.dp)) {
                                                val openSearch = { navigate(Screen.SEARCH) }
                                                LauncherSearchField("", {}, searchPrefs.barText, openSearch, onVoice.takeIf { searchPrefs.voice },
                                                    state.prefs.appearance.search, onActivate = openSearch)
                                            }
                                        }
                                        Column(Modifier.fillMaxSize()) {
                                            if (desktopSearch && !bottomSearch) desktopSearchBar()
                                            // Multi-page desktop pagination header
                                            val pageCount = state.prefs.desktop.pageCount
                                            if (pageCount > 1) {
                                                Row(
                                                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                                    horizontalArrangement = Arrangement.Center,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    if (state.prefs.behavior.pageIndicators) {
                                                        PageIndicators(pageCount, currentDesktopPage, onSelectPage = { currentDesktopPage = it })
                                                    } else {
                                                        IconButton(onClick = { currentDesktopPage-- }, enabled = currentDesktopPage > 0) {
                                                            Icon(Icons.Rounded.ChevronLeft, "Previous desktop page")
                                                        }
                                                        Text("Desktop ${currentDesktopPage + 1} of $pageCount")
                                                        IconButton(onClick = { currentDesktopPage++ }, enabled = currentDesktopPage < pageCount - 1) {
                                                            Icon(Icons.Rounded.ChevronRight, "Next desktop page")
                                                        }
                                                    }
                                                }
                                            }

                                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                                WidgetCanvas(
                                                    controller = widgets,
                                                    prefs = state.prefs.desktop,
                                                    widgets = pageWidgets,
                                                    onChange = { list ->
                                                        model.store.update { current ->
                                                            if (current.prefs.desktop.preventChanges) current else current.copy(widgets = mergeWidgetEdits(current.widgets, pageWidgets, list))
                                                        }
                                                    },
                                                    modifier = Modifier.fillMaxSize(),
                                                    onCanvasBounds = { desktopBounds = it },
                                                    blocked = pageObstacles,
                                                    isActive = manager.current == Screen.DESKTOP && (!horizontalPaging || !pager.isScrollInProgress),
                                                    placeholderOverflow = unplaced,
                                                    overlay = {
                                                        val grid = state.prefs.desktop.grid.copy(columns = state.prefs.desktop.columns, rows = state.prefs.desktop.rows)
                                                        PositionedWorkspace("desktop:$currentDesktopPage", state, apps, model.apps, grid, badges, actions, Modifier.fillMaxSize())
                                                        val cellWidth = maxWidth / grid.columns
                                                        val cellHeight = maxHeight / grid.rows
                                                        pagePlaceholders.first.forEach { item ->
                                                            key(item.key) {
                                                                PendingWidgetTile(item, widgets, Modifier.offset(x = cellWidth * item.column, y = cellHeight * item.row)
                                                                    .width(cellWidth * item.columns).height(cellHeight * item.rows), enabled = !state.prefs.desktop.preventChanges) {
                                                                    removePlaceholder(item)
                                                                }
                                                            }
                                                        }
                                                    },
                                                    onWidgetDeleted = { deleted ->
                                                        finishWidgetRemoval()
                                                        widgets.deferRemoval(deleted.id)
                                                        lastDeletedWidget = deleted
                                                        lastDeletedAppKey = null
                                                        snackbarMessage = "Widget deleted"
                                                        snackbarVisible = true
                                                        undoSignal++
                                                    }
                                                )
                                                if (!desktopPrefs.preventChanges && pageWidgets.isEmpty() && state.pendingWidgets.none { it.page == currentDesktopPage } &&
                                                    state.workspaceKeys("desktop:$currentDesktopPage").isEmpty() && desktopPrefs.hint) {
                                                    ExtendedFloatingActionButton(
                                                        onClick = actions.widgets,
                                                        containerColor = MaterialTheme.colorScheme.primary,
                                                        contentColor = Ink,
                                                        shape = RoundedCornerShape(24.dp),
                                                        modifier = Modifier.align(Alignment.BottomCenter)
                                                            .then(if (bottomSearch) Modifier else Modifier.navigationBarsPadding()).padding(bottom = 20.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                                        Spacer(Modifier.width(8.dp))
                                                        Text("Add Widget", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                                    }
                                                }
                                            }
                                            if (bottomSearch) desktopSearchBar()
                                        }
                                    }
                                }
                            }
                        }

                        fun workspacePage(screen: Screen): Screen = when {
                            screen == Screen.SEARCH || horizontalPaging && screen in horizontalScreens -> Screen.HOME
                            verticalPaging && screen == Screen.FAVORITES -> Screen.HOME
                            else -> screen
                        }
                        val workspaceScreen = workspacePage(manager.current)
                        val searchPreview = previewTarget != null && (searching || previewTarget == Screen.SEARCH)
                        val previewPage = previewTarget?.let(::workspacePage)?.takeUnless { it == workspaceScreen || searchPreview }
                        val workspaceMotion = remember { SeekableTransitionState(workspaceScreen) }
                        LaunchedEffect(workspaceScreen, previewPage, behavior.animations, drag.active != null) {
                            when {
                                previewPage != null -> snapshotFlow { workspacePreview?.takeIf { workspacePage(it.to) == previewPage }?.progress }
                                    .filterNotNull().collect { workspaceMotion.seekTo(it, previewPage) }
                                !behavior.animations || drag.active != null -> workspaceMotion.snapTo(workspaceScreen)
                                else -> workspaceMotion.animateTo(workspaceScreen)
                            }
                        }
                        LaunchedEffect(searching, searchPreview, behavior.animations, behavior.verticalTransition, drag.active != null) {
                            when {
                                searchPreview -> snapshotFlow { workspacePreview?.takeIf { (it.to == Screen.SEARCH) != searching }?.progress }
                                    .filterNotNull().collect { searchMotion.seekTo(it, !searching) }
                                !behavior.animations || behavior.verticalTransition == "None" || drag.active != null -> searchMotion.snapTo(searching)
                                else -> searchMotion.animateTo(searching)
                            }
                        }
                        Box(Modifier.fillMaxSize()) {
                        // Keep the workspace composed while search is open, ready for a held icon.
                        rememberTransition(workspaceMotion, label = "Directional workspace").AnimatedContent(
                            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (drag.active != null) 1f else workspaceAlpha }
                                .then(if (searching) Modifier.clearAndSetSemantics {} else Modifier),
                            transitionSpec = {
                                val horizontal = initialState.y == 0 && targetState.y == 0
                                val transition = if (horizontal) state.prefs.behavior.horizontalTransition else state.prefs.behavior.verticalTransition
                                if (drag.active != null || !state.prefs.behavior.animations || transition == "None") {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else if (transition == "Slide") {
                                    val sign = if (targetState.y > initialState.y) 1 else -1
                                    slideInVertically(tween(240)) { it * sign } togetherWith slideOutVertically(tween(240)) { -it * sign }
                                } else if (transition == "Zoom") {
                                    val incoming = if (horizontal) targetState.x - initialState.x else targetState.y - initialState.y
                                    val scale = if (incoming > 0) .15f else -.15f
                                    (fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 1f + scale)) togetherWith
                                        (fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 1f - scale))
                                } else if (horizontal) {
                                    val sign = if (targetState.x > initialState.x) 1 else -1
                                    (fadeIn(tween(200)) + slideInHorizontally(tween(200)) { it * sign / 6 }) togetherWith
                                        (fadeOut(tween(200)) + slideOutHorizontally(tween(200)) { -it * sign / 6 })
                                } else {
                                    val sign = if (targetState.y > initialState.y) 1 else -1
                                    (fadeIn(tween(200)) + slideInVertically(tween(200)) { it * sign / 6 }) togetherWith
                                        (fadeOut(tween(200)) + slideOutVertically(tween(200)) { -it * sign / 6 })
                                }
                            }
                        ) { screen ->
                            val renderWorkspace: @Composable () -> Unit = {
                                if (horizontalPaging && screen == Screen.HOME) {
                                    Box(Modifier.fillMaxSize().clipToBounds()) {
                                        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(),
                                            reverseLayout = LocalLayoutDirection.current == LayoutDirection.Rtl,
                                            beyondViewportPageCount = 1,
                                            key = { horizontalScreens[it] }, userScrollEnabled = swipeWithPager && workspacePointerCount < 2 && drag.active == null &&
                                                manager.current in horizontalScreens && (!verticalPaging || !verticalPager.isScrollInProgress)) { page -> renderPage(horizontalScreens[page]) }
                                        val homePage = horizontalScreens.indexOf(Screen.HOME)
                                        val dockHideProgress by remember(pager, homePage) {
                                            derivedStateOf {
                                                (kotlin.math.abs(pager.currentPage - homePage + pager.currentPageOffsetFraction) * 2f).coerceIn(0f, 1f)
                                            }
                                        }
                                        if (state.prefs.dock.enabled) {
                                            Box(Modifier.align(DockEdge.from(state.prefs.dock.side).alignment)) {
                                                FloatingDock(state, apps, model.apps, badges, actions, pager.isScrollInProgress, onDockScrollTouch) { dockHideProgress }
                                            }
                                        }
                                    }
                                } else renderPage(screen)
                            }
                            if (verticalPaging && screen == Screen.HOME) {
                                // Nested scrolling lets Favorites consume list movement before returning Home.
                                VerticalPager(state = verticalPager, modifier = Modifier.fillMaxSize().clipToBounds(),
                                    beyondViewportPageCount = 1,
                                    userScrollEnabled = swipeWithVerticalPager && workspacePointerCount < 2 && drag.active == null &&
                                        !pager.isScrollInProgress && (manager.current == Screen.HOME || manager.current == Screen.FAVORITES)) { page ->
                                    if (page == 0) renderWorkspace() else renderPage(Screen.FAVORITES)
                                }
                            } else renderWorkspace()
                        }
                        val searchZoom = behavior.verticalTransition == "Zoom"
                        searchTransition.AnimatedVisibility(
                            visible = { it },
                            enter = fadeIn(tween(160)) + if (searchZoom) scaleIn(tween(160), initialScale = .85f)
                                else slideInVertically(tween(160)) { -it / 8 },
                            exit = fadeOut(tween(160)) + if (searchZoom) scaleOut(tween(160), targetScale = .85f)
                                else slideOutVertically(tween(160)) { -it / 8 }
                        ) {
                            Box(Modifier.fillMaxSize().clickable(
                                interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}
                            )) { renderPage(Screen.SEARCH) }
                        }
                        }

                        val bottomDock = state.prefs.dock.takeIf { manager.current == Screen.HOME && it.enabled && it.side == "Bottom" }
                        androidx.compose.animation.AnimatedVisibility(
                            visible = state.prefs.behavior.pageIndicators && horizontalScreens.size > 1 &&
                                manager.current in horizontalScreens && pageIndicatorsVisible,
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 8.dp + (bottomDock?.thickness() ?: 0.dp)),
                            enter = if (state.prefs.behavior.animations) fadeIn(tween(100)) else EnterTransition.None,
                            exit = if (state.prefs.behavior.animations) fadeOut(tween(1000)) else ExitTransition.None
                        ) {
                            PageIndicators(
                                pageCount = horizontalScreens.size,
                                currentPage = if (horizontalPaging) pager.currentPage else horizontalScreens.indexOf(manager.current).coerceAtLeast(0),
                                onSelectPage = { idx -> navigate(horizontalScreens[idx]) }
                            )
                        }
                    }

                }

                val currentFolder = folder?.let { selected -> state.folders.find { it.id == selected.id } }
                if (currentFolder != null) {
                    FolderOverlay(currentFolder, folderFromDock, state, apps, model.apps, actions.copy(menu = actions.folderMenu), { folder = null })
                }
                MaterialTheme(colorScheme = baseScheme) {
                folderMenu?.let { selected ->
                    FolderContextMenu(selected, drag.menuAnchor, state.folderLocked(selected.id), {
                        folderMenu = null
                        editingFolderId = selected.id
                    }, { folderMenu = null }, onRemove = {
                        model.store.update { applyFolderDrop(it, selected.id, null, AppDropTarget.Remove).state }
                        folderMenu = null
                    })
                }
                editingFolder?.let { selected ->
                    FolderEditor(selected, apps, { edited ->
                        model.store.update { current ->
                            if (current.folderLocked(edited.id)) current else current.copy(folders = current.folders.map {
                                if (it.id == edited.id) {
                                    val removed = it.apps.toSet() - edited.apps.toSet()
                                    it.copy(name = edited.name, apps = edited.apps, entryOrder = it.entryOrder.filterNot { key -> key in removed })
                                } else it
                            })
                        }
                        editingFolderId = null
                    }, { editingFolderId = null }, state.overrides)
                }
                }
                DeletionSnackbar(snackbarVisible, snackbarMessage, undoRemoval, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
                val canSwitchWhileDragging = folder?.id?.let(drag.dismissedFolders::contains) ?: true
                if (drag.active != null && canSwitchWhileDragging && panel.isEmpty() && Screen.DESKTOP in state.prefs.navigation.enabledScreens) {
                    val destination = when (manager.current) {
                        Screen.HOME -> Screen.DESKTOP.takeUnless { state.prefs.desktop.preventChanges }
                        Screen.DESKTOP -> Screen.HOME.takeUnless { state.prefs.home.preventChanges &&
                            (!state.prefs.dock.enabled || state.prefs.dock.preventChanges) }
                        else -> null
                    }
                    if (destination != null) {
                        val topDock = state.prefs.dock.takeIf { manager.current == Screen.HOME && it.enabled && it.side == "Top" }
                        DragScreenSwitch(drag, destination, navigate, Modifier.align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp + (topDock?.thickness() ?: 0.dp)))
                    }
                }
                AppDragOverlay(drag, state, model.apps)
                MaterialTheme(colorScheme = baseScheme) {
                if (widgetPicker) WidgetPicker(
                    controller = widgets, prefs = state.prefs.desktop, page = currentDesktopPage, canvasBounds = desktopBounds,
                    onSelect = { provider, location ->
                        widgetPicker = false
                        widgets.add(provider, location)
                    },
                    onDismiss = { widgetPicker = false }
                )
                }

            MaterialTheme(colorScheme = baseScheme) {
            CompositionLocalProvider(LocalContentColor provides baseScheme.onSurface) {
                if (appMenu != null && drag.active == null) AppContextMenu(
                    app = appMenu!!,
                    anchor = drag.menuAnchor,
                    state = state,
                    repository = model.apps,
                    onEdit = { editAppKey = appMenu?.key; appMenu = null },
                    onDismiss = { appMenu = null },
                    source = appMenuScreen,
                    fromDock = appMenuFromDock,
                    folderId = appMenuFolderId,
                    onPin = { area ->
                        val key = appMenu!!.key
                        scope.launch {
                            model.store.updateAndAwait { current ->
                                if (key in current.layoutApps(area)) current else {
                                    val result = applyAppDrop(current, key, null, AppDropTarget.Area(area))
                                    require(result.error == null) { result.error.orEmpty() }
                                    result.state
                                }
                            }.onFailure { toast(it.message ?: "The app could not be pinned") }
                        }
                    },
                    onChangeVisibility = {
                        val key = appMenu!!.key
                        model.store.update { current ->
                            val hidden = if (key in current.hiddenApps) current.hiddenApps - key else current.hiddenApps + key
                            current.copy(hiddenApps = hidden)
                        }
                    },
                    onLaunchShortcut = { actions.shortcut(it) },
                    onPinShortcut = { shortcut ->
                        val serial = appMenu!!.key.substringAfterLast('|').toLongOrNull()
                        if (serial != null) {
                            val pinned = PinnedShortcut(shortcut.id, shortcut.packageName, shortcut.label, serial)
                            scope.launch {
                                model.store.updateAndAwait { current ->
                                    require(!current.prefs.home.preventChanges) { "Home is locked" }
                                    if (current.shortcuts.any { it.container == "home" && it.layoutKey == pinned.layoutKey }) current
                                    else {
                                        require(current.shortcuts.size < MAX_SAVED_SHORTCUTS) { "The shortcut limit has been reached" }
                                        require(current.layoutSpace(LayoutArea.HOME) > 0) { "Home is full. Remove an entry or increase the grid size." }
                                        current.copy(shortcuts = current.shortcuts + pinned)
                                    }
                                }.onFailure { toast(it.message ?: "The shortcut could not be pinned") }
                            }
                        }
                    },
                    onRemove = {
                        val key = appMenu!!.key
                        val desktopPage = appMenuDesktopPage
                        val sourceFolder = appMenuFolderId
                        if (sourceFolder != null) model.store.update { current ->
                            applyAppDrop(current, key, null, AppDropTarget.Remove, sourceFolder).state
                        } else if (appMenuScreen == Screen.DESKTOP && !appMenuFromDock) model.store.update { current ->
                            if (current.prefs.desktop.preventChanges) current else current.copy(desktopApps = current.desktopApps.mapValues { (page, keys) -> if (page == desktopPage) keys - key else keys })
                        } else {
                            val area = if (appMenuFromDock) LayoutArea.DOCK else if (appMenuScreen == Screen.FAVORITES) LayoutArea.FAVORITES else LayoutArea.HOME
                            removeEntry(key, area)
                        }
                        appMenu = null
                    }
                )

                if (editApp != null) EditAppDialog(
                    app = editApp!!,
                    state = state,
                    update = model.store::updateAndAwait,
                    onDismiss = { editAppKey = null }
                )

                // Workspace actions use the same tonal surfaces as settings.
                if (emptyMenu) EmptySpaceMenuDialog(
                    onWallpaper = { emptyMenu = false; SystemActions.wallpaper(activity) },
                    onAddWidget = { emptyMenu = false; actions.widgets() },
                    onSettings = { emptyMenu = false; panel = "settings" },
                    onManageLayout = { emptyMenu = false; panel = "layout" },
                    onDismiss = { emptyMenu = false },
                    showSettings = state.prefs.behavior.contextSettings
                )

            }
            }
            }
        }
        }
    }
}
@Composable
private fun Modifier.systemBarBackground(prefs: AppearancePrefs): Modifier {
    if (!prefs.customBarColor) return this
    val status = WindowInsets.statusBars
    val navigation = WindowInsets.navigationBars
    val statusColor = parseColor(prefs.statusColor, Color.Transparent)
    val navigationColor = parseColor(prefs.navigationColor, Color.Transparent)
    return drawWithContent {
        drawContent()
        val top = status.getTop(this).toFloat()
        if (top > 0f) drawRect(statusColor, size = Size(size.width, top))
        val left = navigation.getLeft(this, layoutDirection).toFloat()
        val right = navigation.getRight(this, layoutDirection).toFloat()
        val bottom = navigation.getBottom(this).toFloat()
        if (left > 0f) drawRect(navigationColor, size = Size(left, size.height))
        if (right > 0f) drawRect(navigationColor, topLeft = Offset(size.width - right, 0f), size = Size(right, size.height))
        if (bottom > 0f) {
            drawRect(navigationColor, topLeft = Offset(left, size.height - bottom),
                size = Size((size.width - left - right).coerceAtLeast(0f), bottom))
        }
    }
}
