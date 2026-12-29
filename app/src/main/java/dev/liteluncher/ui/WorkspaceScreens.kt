@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.liteluncher.ui

import dev.liteluncher.ui.CompactAlertDialog as AlertDialog

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.liteluncher.data.*
import dev.liteluncher.platform.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.Collator
import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun HomeScreen(
    state: LauncherState,
    apps: List<AppEntry>,
    repository: AppsRepository,
    badges: Map<String, Int>,
    actions: WorkspaceActions,
    onEmpty: () -> Unit,
    onDoubleTap: (() -> Unit)?,
    onVoice: (() -> Unit)? = null,
    showDock: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
    onDockScrollTouch: (Boolean) -> Unit = {}
) {
    val prefs = state.prefs.home
    val appsByKey = remember(apps) { apps.associateBy { it.key } }
    val selected = remember(state.homeApps, appsByKey) { state.homeApps.mapNotNull(appsByKey::get) }
    val foldersById = remember(state.folders) { state.folders.associateBy { it.id } }
    val folders = remember(state.homeFolders, foldersById) { state.homeFolders.mapNotNull(foldersById::get) }
    val homeShortcuts = remember(state.shortcuts) { state.shortcuts.filter { it.container == "home" } }
    val context = LocalContext.current
    val showSearchBar = Screen.HOME in state.prefs.search.barScreens && Screen.SEARCH in state.prefs.navigation.enabledScreens
    val barAtBottom = state.prefs.search.barAtBottom
    val dock = state.prefs.dock
    val dockEdge = DockEdge.from(dock.side)
    val dockInset = if (dock.enabled) dock.thickness() else 0.dp
    val sideInset = Modifier.absolutePadding(left = if (dockEdge == DockEdge.LEFT) dockInset else 0.dp,
        right = if (dockEdge == DockEdge.RIGHT) dockInset else 0.dp)

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize()
            .appDropTarget(AppDropTarget.Area(LayoutArea.HOME))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}, onLongClick = onEmpty, onDoubleClick = onDoubleTap
            )
            .padding(horizontal = prefs.borderPaddingDp.dp)
    ) {
        if (dock.enabled && dockEdge == DockEdge.TOP) Spacer(Modifier.height(dockInset))
        if (showSearchBar && !barAtBottom) {
            Spacer(Modifier.height(8.dp))
            LauncherSearchField(
                query = "",
                onQuery = { actions.navigate(Screen.SEARCH) },
                placeholder = state.prefs.search.barText,
                onSubmit = { actions.navigate(Screen.SEARCH) },
                onVoice = onVoice.takeIf { state.prefs.search.voice },
                theme = state.prefs.appearance.search,
                onActivate = { actions.navigate(Screen.SEARCH) }
            )
            Spacer(Modifier.height(8.dp))
        }

        if (state.prefs.clock.enabled) {
            ClockHeader(state.prefs.clock)
        } else {
            Spacer(Modifier.height(32.dp))
        }

        if (prefs.listMode || state.positions.any { it.container == "home" } || state.workspaceKeys("home").size > prefs.columns * prefs.rows || selected.size < state.homeApps.size) {
            PositionedWorkspace("home", state, apps, repository, prefs, badges, actions,
                Modifier.weight(1f).fillMaxWidth().then(sideInset), listState = listState)
        } else if (selected.isEmpty() && folders.isEmpty() && homeShortcuts.isEmpty()) {
            Box(Modifier.weight(1f)) {
                EmptyCard(Icons.Rounded.Home, "A home of your own", "Hold an app in the app drawer to add it to Home.", "Add apps", { actions.navigate(Screen.APPS) })
            }
        } else {
            val slotCount = prefs.rows * prefs.columns
            val filledSlots = selected.size + folders.size + homeShortcuts.size
            BoxWithConstraints(Modifier.weight(1f).then(sideInset)) {
            val spacing = if (prefs.listMode) (prefs.spacing / 2).dp else 0.dp
            val rowHeight = if (prefs.listMode) 88.dp else (maxHeight / prefs.rows)
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (prefs.listMode) 1 else prefs.columns),
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = prefs.listMode,
                horizontalArrangement = Arrangement.spacedBy((prefs.spacing / 4).dp),
                verticalArrangement = Arrangement.spacedBy(spacing)
            ) {
                items(selected.take(slotCount), key = { it.key }) { app ->
                    if (prefs.listMode) Box(Modifier.height(rowHeight)) {
                        AppListRow(app, repository, state, { actions.launch(app) }, { actions.menu(app) }, prefs, !prefs.preventChanges, LayoutArea.HOME,
                            badgeCount = badges[app.badgeKey] ?: 0)
                    }
                    else AppTile(app, repository, state, prefs, badges[app.badgeKey] ?: 0, { actions.launch(app) }, { actions.menu(app) }, Modifier.fillMaxWidth().height(rowHeight),
                        draggable = !prefs.preventChanges, dragArea = LayoutArea.HOME)
                }
                items(folders.take((slotCount - selected.size).coerceAtLeast(0)), key = { "folder:${it.id}" }) { folder ->
                    FolderTile(folder, apps, repository, state, prefs, { actions.folder(folder, false) }, { actions.folderActions(folder) }, Modifier.fillMaxWidth().height(rowHeight))
                }
                items(homeShortcuts.take((slotCount - selected.size - folders.size).coerceAtLeast(0)), key = { it.layoutKey }) { shortcut ->
                    val app = remember(apps, shortcut.packageName, shortcut.userSerial) {
                        apps.firstOrNull { it.packageName == shortcut.packageName && it.key.substringAfterLast('|').toLongOrNull() == shortcut.userSerial }
                    }
                    val backup = rememberBackupBitmap(shortcut.backupIcon, repository)
                    Column(
                        Modifier.height(rowHeight).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .semantics { contentDescription = shortcut.label }.combinedClickable(onClick = {
                            val user = app?.user ?: context.getSystemService(android.os.UserManager::class.java)
                                ?.getUserForSerialNumber(shortcut.userSerial)
                            if (user != null) actions.shortcut(NativeShortcut(shortcut.id, shortcut.packageName, shortcut.label, user))
                            else android.widget.Toast.makeText(context, "This shortcut's profile is unavailable", android.widget.Toast.LENGTH_SHORT).show()
                        }, onLongClick = { actions.update { current ->
                            if (current.prefs.home.preventChanges) current else current.copy(shortcuts = current.shortcuts - shortcut)
                        } }).padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box {
                            if (backup != null) Image(backup.asImageBitmap(), shortcut.label, Modifier.size((56 * prefs.iconScale).dp), contentScale = ContentScale.Fit)
                            else if (app != null) AppIcon(app, repository, state, (56 * prefs.iconScale).toInt())
                            else Icon(Icons.AutoMirrored.Rounded.Shortcut, null, modifier = Modifier.size(48.dp))
                            Icon(Icons.AutoMirrored.Rounded.Shortcut, null, tint = Cerulean, modifier = Modifier.align(Alignment.BottomEnd).size(16.dp).background(Ink, CircleShape))
                        }
                        if (prefs.labels) Text(shortcut.label, fontSize = (12 * prefs.textScale).sp, maxLines = if (prefs.multiline) 2 else 1, modifier = Modifier.padding(top = 8.dp))
                    }
                }
                repeat((slotCount - filledSlots.coerceAtLeast(0)).coerceAtLeast(0)) {
                    item { Box(Modifier.fillMaxWidth().height(if (prefs.listMode) 0.dp else rowHeight)) }
                }
            }
            }
        }

        if (showSearchBar && barAtBottom) {
            Spacer(Modifier.height(8.dp))
            LauncherSearchField(
                query = "",
                onQuery = { actions.navigate(Screen.SEARCH) },
                placeholder = state.prefs.search.barText,
                onSubmit = { actions.navigate(Screen.SEARCH) },
                onVoice = onVoice.takeIf { state.prefs.search.voice },
                theme = state.prefs.appearance.search,
                onActivate = { actions.navigate(Screen.SEARCH) }
            )
        }
        if (dock.enabled && dockEdge == DockEdge.BOTTOM) Spacer(Modifier.navigationBarsPadding().height(dockInset))
        else if (showSearchBar && barAtBottom) Spacer(Modifier.navigationBarsPadding().height(8.dp))
        else Spacer(Modifier.height(8.dp))
    }
        if (showDock && state.prefs.dock.enabled) {
            Box(Modifier.align(dockEdge.alignment)) {
                FloatingDock(state, apps, repository, badges, actions, onScrollTouch = onDockScrollTouch)
            }
        }
    }
}

@Composable
internal fun ClockHeader(prefs: ClockPrefs, modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(ZonedDateTime.now()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                now = ZonedDateTime.now()
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
            }, ContextCompat.RECEIVER_EXPORTED)
        }.isSuccess
        onDispose { if (registered) context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(lifecycle, prefs.analog) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val interval = if (prefs.analog) 1_000L else 60_000L
            while (true) {
                now = ZonedDateTime.now()
                delay(interval - System.currentTimeMillis() % interval)
            }
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val dateFormatter = remember(locale, prefs.showDay, prefs.showYear) {
        val skeleton = (if (prefs.showDay) "EEEE" else "") + (if (prefs.showYear) "y" else "") + "MMMd"
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    }
    val color = parseColor(prefs.color, Mist)
    val accent = MaterialTheme.colorScheme.primary
    val font = when (prefs.font) {
        "Serif" -> FontFamily.Serif
        "Monospace" -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    val clockApp = prefs.clockApp
    val textScale = prefs.textScale.coerceIn(0.5f, 1.5f)
    val clockShadow = Shadow(color = Color(0x40000000), offset = Offset(0f, 4f), blurRadius = 8f)

    val onClockClick: () -> Unit = {
        val launched = when {
            '|' in clockApp -> SystemActions.openLauncherApp(context, clockApp)
            clockApp.isNotBlank() && clockApp != "Clock" -> context.packageManager.getLaunchIntentForPackage(clockApp)
                ?.let { SystemActions.open(context, it) } ?: false
            else -> false
        }
        if (!launched) SystemActions.open(context, Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
    }

    Column(modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, bottom = 12.dp)) {
        if (prefs.analog) {
            // Analog clock rendering
            Box(Modifier.size((110 * prefs.size / 52f * textScale).dp)
                .semantics { contentDescription = "Time ${now.format(DateTimeFormatter.ofPattern(if (prefs.use24Hour) "HH:mm" else "h:mm a", Locale.getDefault()))}" }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClockClick
                ).align(Alignment.Start), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val radius = (size.minDimension / 2f - 2.dp.toPx()).coerceAtLeast(0f)
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(color = color.copy(alpha = 0.15f), radius = radius)
                    drawCircle(color = color, radius = radius, style = Stroke(width = 2.dp.toPx()))

                    val hour = now.hour % 12 + now.minute / 60f
                    val minute = now.minute + now.second / 60f
                    val hourAngle = Math.toRadians((hour * 30 - 90).toDouble())
                    val minuteAngle = Math.toRadians((minute * 6 - 90).toDouble())

                    drawLine(
                        color = color,
                        start = center,
                        end = Offset((center.x + radius * 0.5f * cos(hourAngle)).toFloat(), (center.y + radius * 0.5f * sin(hourAngle)).toFloat()),
                        strokeWidth = 3.dp.toPx()
                    )
                    drawLine(
                        color = color,
                        start = center,
                        end = Offset((center.x + radius * 0.75f * cos(minuteAngle)).toFloat(), (center.y + radius * 0.75f * sin(minuteAngle)).toFloat()),
                        strokeWidth = 2.dp.toPx()
                    )
                    drawCircle(color = accent, radius = 3.dp.toPx(), center = center)
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClockClick
                )
            ) {
                val timeStr = now.format(DateTimeFormatter.ofPattern(if (prefs.use24Hour) "HH:mm" else "h:mm"))
                Text(
                    text = timeStr,
                    color = color,
                    fontSize = (prefs.size * textScale).sp,
                    fontFamily = font,
                    fontWeight = if (prefs.font == "Bold") FontWeight.Bold else FontWeight.Light,
                    letterSpacing = (-1).sp,
                    lineHeight = (prefs.size * textScale + 2).sp,
                    style = TextStyle(shadow = clockShadow)
                )
                if (!prefs.use24Hour) {
                    Text(
                        text = now.format(DateTimeFormatter.ofPattern("a")),
                        color = color.copy(alpha = .7f),
                        fontSize = (prefs.size * 0.43f * textScale).sp,
                        fontWeight = FontWeight.Normal,
                        style = TextStyle(shadow = clockShadow),
                        modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
                    )
                }
            }

        }
            if (prefs.showDate) {
                Text(
                    text = now.format(dateFormatter),
                    color = color,
                    fontSize = (16 * textScale).sp,
                    fontFamily = font,
                    style = TextStyle(shadow = clockShadow),
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClockClick
                    )
                )
            }
    }
}

private sealed interface DrawerRow {
    data class Header(val letter: String) : DrawerRow
    data class App(val app: AppEntry) : DrawerRow
}

private data class DrawerContent(
    val query: String, val rows: List<DrawerRow>, val positions: Map<String, Int>, val firstApp: AppEntry?
)
private data class LabeledApp(val app: AppEntry, val label: String)

@Composable
fun AppDrawer(
    state: LauncherState,
    apps: List<AppEntry>,
    repository: AppsRepository,
    badges: Map<String, Int>,
    actions: WorkspaceActions,
    onVoice: (() -> Unit)? = null,
    active: Boolean = true
) {
    var filter by rememberSaveable { mutableStateOf("") }
    var submittedFilter by remember { mutableStateOf<String?>(null) }
    val prefs = state.prefs.drawer
    val activeFilter = if (Screen.APPS in state.prefs.search.barScreens) filter.trim() else ""
    LaunchedEffect(state.prefs.search.barScreens) {
        if (Screen.APPS !in state.prefs.search.barScreens) filter = ""
    }
    val locale = LocalConfiguration.current.locales[0]
    val drawerApps = remember(apps, state.hiddenApps, state.overrides, locale) {
        mutableStateOf<List<LabeledApp>?>(null)
    }
    LaunchedEffect(drawerApps) {
        drawerApps.value = withContext(Dispatchers.Default) {
            val collator = Collator.getInstance(locale)
            apps.filter { it.key !in state.hiddenApps }
                .map { LabeledApp(it, state.overrides[it.key]?.label?.ifBlank { it.label } ?: it.label) }
                .sortedWith { a, b -> collator.compare(a.label, b.label) }
        }
    }
    val sortedApps = drawerApps.value
    val drawerContent = remember(sortedApps, activeFilter) {
        mutableStateOf<DrawerContent?>(null)
    }
    LaunchedEffect(drawerContent) {
        if (sortedApps == null) return@LaunchedEffect
        drawerContent.value = withContext(Dispatchers.Default) {
            val workContext = currentCoroutineContext()
            val grouped = sortedApps.filter {
                workContext.ensureActive()
                it.label.contains(activeFilter, true)
            }.groupBy { app ->
                val first = app.label.firstOrNull()?.let { letter ->
                    if (letter.code < 128) letter.uppercaseChar()
                    else Normalizer.normalize(letter.toString(), Normalizer.Form.NFD).firstOrNull()?.uppercaseChar()
                }
                when {
                    first == null -> "#"
                    first in 'A'..'Z' -> first.toString()
                    first.isDigit() -> "1"
                    else -> "#"
                }
            }.toSortedMap(compareBy { if (it == "#") "00" else if (it == "1") "01" else it })
            val positions = mutableMapOf<String, Int>()
            val rows = buildList<DrawerRow> {
                grouped.forEach { (letter, group) ->
                    workContext.ensureActive()
                    positions[letter] = size
                    add(DrawerRow.Header(letter))
                    group.forEach { add(DrawerRow.App(it.app)) }
                }
            }
            DrawerContent(activeFilter, rows, positions, rows.firstNotNullOfOrNull { (it as? DrawerRow.App)?.app })
        }
    }
    val content = drawerContent.value
    LaunchedEffect(content, submittedFilter, active) {
        if (!active) submittedFilter = null
        else if (content != null && content.query == submittedFilter && content.query == filter.trim()) {
            submittedFilter = null
            content.firstApp?.let(actions.launch)
        }
    }
    val rows = content?.rows.orEmpty()
    val grid = rememberLazyGridState()
    val letters = remember { listOf("#", "1") + ('A'..'Z').map { it.toString() } }
    val positions = content?.positions.orEmpty()
    var scrubLetter by remember { mutableStateOf<String?>(null) }
    var scrubY by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val visibleLetter by remember(positions) { derivedStateOf {
        positions.entries.lastOrNull { it.value <= grid.firstVisibleItemIndex }?.key
    } }
    fun scrollTo(letter: String) {
        val index = letters.indexOf(letter)
        val nearest = letters.drop(index.coerceAtLeast(0)).firstOrNull { it in positions } ?: positions.keys.lastOrNull() ?: return
        positions[nearest]?.let { grid.requestScrollToItem(it) }
    }
    val showSearchBar = Screen.APPS in state.prefs.search.barScreens
    var searchBarHeight by remember { mutableStateOf(0.dp) }
    val searchField = @Composable {
        Box(Modifier.then(if (state.prefs.search.barAtBottom) Modifier.navigationBarsPadding() else Modifier)
            .onSizeChanged { searchBarHeight = with(density) { it.height.toDp() } }
            .padding(end = 10.dp, top = 8.dp, bottom = 8.dp)) {
            LauncherSearchField(filter, { filter = it; submittedFilter = null }, state.prefs.search.barText,
                { submittedFilter = filter.trim() },
                onVoice.takeIf { state.prefs.search.voice && Screen.SEARCH in state.prefs.navigation.enabledScreens },
                state.prefs.appearance.search)
        }
    }

    val index = state.prefs.drawerIndex
    Box(Modifier.fillMaxSize().absolutePadding(
        left = if (index == DrawerIndex.LEFT) 2.dp else prefs.borderPaddingDp.dp,
        right = if (index == DrawerIndex.LEFT) prefs.borderPaddingDp.dp else 2.dp)) {
    Column(Modifier.fillMaxSize().absolutePadding(
        left = if (index == DrawerIndex.LEFT) 28.dp else 0.dp,
        right = if (index == DrawerIndex.RIGHT) 28.dp else 0.dp).imePadding()) {
        if (showSearchBar && !state.prefs.search.barAtBottom) searchField()
        if (rows.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (content != null) EmptyCard(Icons.Rounded.SearchOff, "No applications found", "Try another name or review your hidden apps in Settings.")
        }
        else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (prefs.listMode) 1 else prefs.columns),
                state = grid,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = if (showSearchBar && state.prefs.search.barAtBottom) PaddingValues(0.dp)
                    else WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues(),
                horizontalArrangement = Arrangement.spacedBy((prefs.spacing / 2).dp),
                verticalArrangement = Arrangement.spacedBy((prefs.spacing / 2).dp)
            ) {
                items(rows.size, key = { index -> when (val row = rows[index]) { is DrawerRow.Header -> "header:${row.letter}"; is DrawerRow.App -> row.app.key } },
                    contentType = { index -> when (rows[index]) { is DrawerRow.Header -> "header"; is DrawerRow.App -> "app" } },
                    span = { index -> if (rows[index] is DrawerRow.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) }) { index ->
                    when (val row = rows[index]) {
                        is DrawerRow.Header -> Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(row.letter, color = LocalContentColor.current, fontSize = 14.sp, modifier = Modifier.width(22.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .1f), thickness = 0.5.dp)
                        }
                        is DrawerRow.App -> if (prefs.listMode) AppListRow(row.app, repository, state, { actions.launch(row.app) }, { actions.menu(row.app) }, prefs,
                            draggable = true, badgeCount = badges[row.app.badgeKey] ?: 0)
                            else AppTile(row.app, repository, state, prefs, badges[row.app.badgeKey] ?: 0, { actions.launch(row.app) }, { actions.menu(row.app) }, Modifier.fillMaxWidth(), draggable = true)
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(20.dp)) }
            }
        }
        if (showSearchBar && state.prefs.search.barAtBottom) searchField()
    }

            // Keep the rail outside IME padding so its letters stay in fixed positions.
            if (index != DrawerIndex.HIDDEN) Box(Modifier.align(if (index == DrawerIndex.LEFT) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight)
                .width(28.dp).fillMaxHeight()
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)).padding(
                top = if (showSearchBar && !state.prefs.search.barAtBottom) searchBarHeight else 0.dp,
                bottom = if (showSearchBar && state.prefs.search.barAtBottom) searchBarHeight else 0.dp
            )) {
            Column(
                Modifier.width(24.dp).fillMaxHeight().padding(vertical = 4.dp).pointerInput(positions) {
                    fun scrub(y: Float) {
                        if (size.height <= 0 || positions.isEmpty()) return
                        scrubY = y.coerceIn(0f, size.height.toFloat())
                        val index = (scrubY / size.height * letters.size).toInt().coerceIn(0, letters.lastIndex)
                        val letter = letters[index]
                        if (scrubLetter != letter) {
                            scrubLetter = letter
                            scrollTo(letter)
                        }
                    }
                    try {
                        detectVerticalDragGestures(
                            onDragStart = { scrub(it.y) },
                            onDragEnd = { scrubLetter = null },
                            onDragCancel = { scrubLetter = null },
                            onVerticalDrag = { change, _ -> scrub(change.position.y) }
                        )
                    } finally {
                        scrubLetter = null
                    }
                },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly
            ) {
                letters.forEach { letter ->
                    Text(
                        text = letter,
                        fontSize = 9.sp,
                        fontWeight = if (letter in positions) FontWeight.Bold else FontWeight.Normal,
                        color = if (letter in positions) LocalContentColor.current.copy(alpha = .7f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .25f),
                        modifier = Modifier.fillMaxWidth().weight(1f)
                            .background(if (letter == (scrubLetter ?: visibleLetter)) MaterialTheme.colorScheme.primary.copy(alpha = .25f) else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable(enabled = letter in positions) { scrollTo(letter) }.wrapContentSize()
                    )
                }
            }
            scrubLetter?.let { letter ->
                Surface(Modifier.absoluteOffset { IntOffset((if (index == DrawerIndex.LEFT) 32 else -54).dp.roundToPx(),
                    scrubY.roundToInt() - 24.dp.roundToPx()) }.size(48.dp),
                    shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                    Box(contentAlignment = Alignment.Center) { Text(letter, fontSize = 24.sp) }
                }
            }
            }
    }
}

@Composable
fun AppListRow(app: AppEntry, repository: AppsRepository, state: LauncherState, onClick: () -> Unit, onLongClick: () -> Unit,
    prefs: GridPrefs = state.prefs.drawer, draggable: Boolean = false, dragArea: LayoutArea? = null,
    modifier: Modifier = Modifier, badgeCount: Int = 0) {
    val label = state.overrides[app.key]?.label?.ifBlank { app.label } ?: app.label
    var iconBounds by remember { mutableStateOf(Rect.Zero) }
    Row(modifier.fillMaxWidth().semantics { contentDescription = label }.clip(RoundedCornerShape(15.dp))
        .appIconGestures(app, dragArea, draggable, onClick, onLongClick, menuBounds = { iconBounds })
        .padding(vertical = 4.dp, horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(app, repository, state, (40 * prefs.iconScale).toInt(), Modifier.onGloballyPositioned { iconBounds = it.boundsInRoot() })
        if (prefs.labels) Text(label, modifier = Modifier.padding(start = 10.dp).weight(1f), fontSize = (14 * prefs.textScale).sp,
            maxLines = if (prefs.multiline) 2 else 1, overflow = TextOverflow.Ellipsis)
        else Spacer(Modifier.weight(1f))
        if (state.prefs.badges.enabled && badgeCount > 0) {
            val showCount = badgeCounts(state.prefs)
            val badgeColor = parseColor(state.prefs.badges.color)
            val badgeSize = ((if (showCount) 19 else 10) * state.prefs.badges.scale).dp
            Box(Modifier.size(badgeSize).background(badgeColor, CircleShape), contentAlignment = Alignment.Center) {
                if (showCount) Text(if (badgeCount > 99) "99+" else "$badgeCount", color = contrastContent(badgeColor), fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Icon(Icons.Rounded.NorthEast, null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun FavoritesScreen(
    state: LauncherState,
    apps: List<AppEntry>,
    repository: AppsRepository,
    badges: Map<String, Int>,
    usage: Map<String, Long>,
    permissionSignal: Int,
    actions: WorkspaceActions,
    onVoice: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState()
) {
    val prefs = state.prefs.favorites
    val excluded = remember(state.hiddenApps, prefs.excluded, prefs.excludeDock, prefs.excludeFolders,
        state.dockApps, state.dockFolders, state.folders, state.favoriteApps) {
        val pinnedKeys = state.favoriteApps.toSet()
        val dockFolders = state.dockFolders.toSet()
        buildSet {
            addAll(state.hiddenApps)
            addAll(prefs.excluded)
            if (prefs.excludeDock) state.dockApps.forEach { if (it !in pinnedKeys) add(it) }
            if (prefs.excludeFolders) state.folders.forEach { folder ->
                if (folder.id in dockFolders) folder.apps.forEach { if (it !in pinnedKeys) add(it) }
            }
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val favorites = remember(state.favoriteApps, state.launches, state.overrides, apps, prefs, usage, excluded, locale) {
        val available = apps.filterNot { it.key in excluded }.associateBy { it.key }
        val collator = Collator.getInstance(locale)
        val labels = available.mapValues { (key, app) -> state.overrides[key]?.label?.ifBlank { app.label } ?: app.label }
        val alphabetically = Comparator<String> { a, b -> collator.compare(labels.getValue(a), labels.getValue(b)) }
        val baseList = if (prefs.byUsage) {
            available.values.filter { (state.launches[it.key] ?: 0) > 0 || (usage[it.key] ?: 0) > 0 }
                .sortedByDescending { (usage[it.key] ?: 0L) + (state.launches[it.key] ?: 0) * 60_000L }
                .map { it.key }
        } else {
            available.keys.sortedWith(alphabetically)
        }
        val combined = (state.favoriteApps.asSequence() + baseList.asSequence()).filter { it in available }
            .distinct().take(prefs.maxItems).toList()
        val alphaOrdered = if (prefs.byUsage) combined else combined.sortedWith(alphabetically)
        val ordered = if (prefs.reverse) alphaOrdered.reversed() else alphaOrdered
        ordered.mapNotNull(available::get)
    }

    val context = LocalContext.current
    val permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    var picker by remember { mutableStateOf(false) }
    val contacts by produceState<List<ContactEntry>?>(null, permissionSignal, prefs.showContacts, permitted, picker) {
        value = if (permitted && prefs.showContacts && picker) withContext(Dispatchers.IO) { repository.contacts() } else null
    }
    val pinned by produceState<List<Pair<String, ContactEntry>>>(emptyList(), state.contacts, permissionSignal, prefs.showContacts, permitted) {
        value = if (permitted && prefs.showContacts)
            withContext(Dispatchers.IO) { repository.pinnedContacts(state.contacts) } else emptyList()
    }
    val referencesByContact = remember(pinned) { pinned.groupBy({ it.second.id }, { it.first }) }
    val columns = if (prefs.grid.listMode) 1 else if (prefs.itemsPerRow > 0) prefs.itemsPerRow else prefs.grid.columns
    val showSearchBar = Screen.FAVORITES in state.prefs.search.barScreens && Screen.SEARCH in state.prefs.navigation.enabledScreens

    Column(Modifier.fillMaxSize().padding(horizontal = prefs.grid.borderPaddingDp.dp)) {
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
        if (showSearchBar && !state.prefs.search.barAtBottom) {
            item {
                Spacer(Modifier.height(8.dp))
                LauncherSearchField(
                    query = "",
                    onQuery = { actions.navigate(Screen.SEARCH) },
                    placeholder = state.prefs.search.barText,
                    onSubmit = { actions.navigate(Screen.SEARCH) },
                    onVoice = onVoice.takeIf { state.prefs.search.voice },
                    theme = state.prefs.appearance.search,
                    onActivate = { actions.navigate(Screen.SEARCH) }
                )
                Spacer(Modifier.height(8.dp))
            }
        }
        item { SectionLabel(if (prefs.byUsage) "Most used & pinned" else "Alphabetical favorites") }
        if (favorites.isEmpty()) item { EmptyCard(Icons.Rounded.StarOutline, "Your favorites find you", "Open apps to see your most used here, or long-press any app to pin it.", "Browse applications", { actions.navigate(Screen.APPS) }) }
        else items(favorites.chunked(columns)) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy((prefs.grid.spacing / 2).dp)) {
                row.forEach { app ->
                    if (prefs.grid.listMode) AppListRow(app, repository, state, { actions.launch(app) }, { actions.menu(app) }, prefs.grid, true, LayoutArea.FAVORITES,
                        badgeCount = badges[app.badgeKey] ?: 0)
                    else AppTile(app, repository, state, prefs.grid, badges[app.badgeKey] ?: 0, { actions.launch(app) }, { actions.menu(app) }, Modifier.weight(1f),
                        draggable = true, dragArea = LayoutArea.FAVORITES)
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (prefs.showContacts) {
            item { SectionLabel("People", "Pin contact", { if (permitted) picker = true else actions.requestContacts() }) }

            items(if (permitted) pinned.distinctBy { it.second.id } else emptyList(), key = { "contact:${it.second.id}" }) { (_, person) ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).combinedClickable(onClick = {
                    SystemActions.open(context, Intent(Intent.ACTION_VIEW, Uri.parse(person.lookupUri)))
                }, onLongClick = {
                    val references = referencesByContact[person.id].orEmpty().toSet()
                    actions.update { it.copy(contacts = it.contacts.filterNot { reference -> reference in references }) }
                }).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) { Text(person.name.take(1), color = MaterialTheme.colorScheme.onSecondaryContainer, fontSize = 17.sp) }
                    Text(person.name, modifier = Modifier.padding(start = 10.dp).weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Icon(Icons.Rounded.ChevronRight, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (permitted && pinned.isEmpty()) item { Text("Pin a contact to add them here.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp)) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    if (showSearchBar && state.prefs.search.barAtBottom) {
        Spacer(Modifier.height(8.dp))
        LauncherSearchField(
            query = "",
            onQuery = { actions.navigate(Screen.SEARCH) },
            placeholder = state.prefs.search.barText,
            onSubmit = { actions.navigate(Screen.SEARCH) },
            onVoice = onVoice.takeIf { state.prefs.search.voice },
            theme = state.prefs.appearance.search,
            onActivate = { actions.navigate(Screen.SEARCH) }
        )
        Spacer(Modifier.height(8.dp))
    }
    }
    if (picker && permitted && prefs.showContacts) AlertDialog(onDismissRequest = { picker = false }, title = { Text("Pin contacts") }, text = {
        LazyColumn(Modifier.heightIn(max = 400.dp)) {
            val choices = contacts
            if (choices == null) item { CircularProgressIndicator() }
            else if (choices.isEmpty()) item { Text("No contacts available on this device.") }
            items(choices.orEmpty(), key = { it.id }) { person ->
                val references = remember(referencesByContact, person) { referencesByContact[person.id].orEmpty().toSet() + person.lookupUri }
                val selected = state.contacts.any { it in references }
                Row(Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox, onValueChange = { next ->
                    actions.update { current ->
                        if (next) current.copy(contacts = (current.contacts + person.lookupUri).distinct())
                        else current.copy(contacts = current.contacts.filterNot { it in references })
                    }
                }), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(selected, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                    Text(person.name, fontSize = 14.sp)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { picker = false }) { Text("Done") } })
}
