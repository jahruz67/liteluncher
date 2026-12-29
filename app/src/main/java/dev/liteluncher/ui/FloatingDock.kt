package dev.liteluncher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.liteluncher.data.*
import dev.liteluncher.platform.AppEntry
import dev.liteluncher.platform.AppsRepository
import kotlinx.coroutines.delay

internal enum class DockEdge(val horizontal: Boolean, val outward: Int, val alignment: Alignment) {
    LEFT(false, -1, AbsoluteAlignment.CenterLeft), RIGHT(false, 1, AbsoluteAlignment.CenterRight),
    TOP(true, -1, Alignment.TopCenter), BOTTOM(true, 1, Alignment.BottomCenter);

    companion object {
        fun from(side: String) = when (side) {
            "Left" -> LEFT
            "Top" -> TOP
            "Bottom" -> BOTTOM
            else -> RIGHT
        }
    }
}

internal fun DockPrefs.thickness(): Dp = if (DockEdge.from(side).horizontal)
    (56 * iconScale + if (labels) 36 else 16).dp else (56 * iconScale + 12).dp.coerceAtLeast(56.dp)

@Composable
internal fun FloatingDock(
    state: LauncherState,
    apps: List<AppEntry>,
    repository: AppsRepository,
    badges: Map<String, Int>,
    actions: WorkspaceActions,
    scrolling: Boolean = false,
    onScrollTouch: (Boolean) -> Unit = {},
    pageAway: () -> Float = { 0f }
) {
    val prefs = state.prefs.dock
    val edge = DockEdge.from(prefs.side)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val hideDelay = prefs.autoHideDelay.takeIf { prefs.autoHide }
    var idleHidden by remember(hideDelay) { mutableStateOf(hideDelay == DockHideDelay.UNTIL_TAPPED) }
    var interaction by remember { mutableIntStateOf(0) }
    var touching by remember { mutableStateOf(false) }
    val accessibility = LocalAccessibilityManager.current
    val drag = LocalAppDrag.current
    val dragging = drag?.active != null
    val sourceFolder = drag?.active?.folderId
    val showInsertion = dragging && (sourceFolder == null || drag?.dismissedFolders?.contains(sourceFolder) == true)
    val target = drag?.hovered?.target
    val hovering = dragging && !prefs.preventChanges && when (target) {
        is AppDropTarget.Area -> target.area == LayoutArea.DOCK
        is AppDropTarget.Folder -> target.area == LayoutArea.DOCK && drag?.active?.movingFolderId == null
        is AppDropTarget.CreateFolder -> target.area == LayoutArea.DOCK
        else -> false
    }
    val animations = state.prefs.behavior.animations
    val hoverProgress by animateFloatAsState(if (hovering) 1f else 0f, tween(if (animations) 180 else 0), label = "Dock drop expansion")
    val hiddenByClock = hideDelay != null && !dragging && idleHidden
    val hidden = !dragging && !(scrolling && prefs.showWhenScrolling) && (hiddenByClock || scrolling && prefs.hideOnScroll)
    LaunchedEffect(hideDelay, interaction, scrolling, dragging, touching, accessibility) {
        val mode = hideDelay ?: return@LaunchedEffect
        if (mode != DockHideDelay.UNTIL_TAPPED) idleHidden = false
        if (!idleHidden && !scrolling && !dragging && !touching) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(mode.visibleMillis, containsControls = true) ?: mode.visibleMillis)
            idleHidden = true
        }
    }
    val revealDock by rememberUpdatedState<() -> Unit> {
        idleHidden = false
        interaction++
    }

    val dockScroll = rememberLazyListState()
    val scrollTouch by rememberUpdatedState(onScrollTouch)
    val dockTouch = Modifier.pointerInput(dockScroll, edge) {
        try {
            awaitPointerEventScope {
                while (true) {
                    touching = awaitPointerEvent().changes.any { it.pressed }
                    scrollTouch(touching && !edge.horizontal && (dockScroll.canScrollBackward || dockScroll.canScrollForward))
                }
            }
        } finally {
            touching = false
            scrollTouch(false)
        }
    }
    val thickness = prefs.thickness()
    val itemLength = (56 * prefs.iconScale + if (edge.horizontal || !prefs.labels) 16 else 36).dp
    val radius = 22.dp
    val shape = when (edge) {
        DockEdge.TOP -> RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
        DockEdge.BOTTOM -> RoundedCornerShape(topStart = radius, topEnd = radius)
        DockEdge.LEFT, DockEdge.RIGHT -> if ((edge == DockEdge.RIGHT) != rtl)
            RoundedCornerShape(topStart = radius, bottomStart = radius) else RoundedCornerShape(topEnd = radius, bottomEnd = radius)
    }
    val theme = state.prefs.appearance.dock
    val accent = MaterialTheme.colorScheme.primary
    val dockModifier = if (edge.horizontal) {
        (if (edge == DockEdge.BOTTOM) Modifier.navigationBarsPadding() else Modifier).fillMaxWidth().height(thickness)
    } else Modifier.fillMaxHeight().width(thickness).windowInsetsPadding(WindowInsets.safeDrawing)
    BoxWithConstraints(dockModifier.graphicsLayer {
        val progress = if (prefs.showWhenScrolling && scrolling) 0f else pageAway()
        translationX = if (edge.horizontal) 0f else size.width * progress * edge.outward
        translationY = if (edge.horizontal) size.height * progress * edge.outward else 0f
    }) {
        val dockRows = remember(state.dockApps, state.dockFolders, state.shortcuts, state.positions) {
            val positions = state.workspacePositions("dock", 1, MAX_LAYOUT_APPS).sortedBy { it.row }
            val placed = positions.mapTo(hashSetOf()) { it.key }
            buildList<String?> {
                for (position in positions) {
                    while (size < position.row) add(null)
                    add(position.key)
                }
                addAll(state.workspaceKeys("dock").filterNot { it in placed })
            }
        }
        val nextKeys = remember(dockRows) {
            var next: String? = null
            dockRows.asReversed().map { key -> next.also { if (key != null) next = key } }.asReversed()
        }
        val totalItems = dockRows.size + if (prefs.allApps) 1 else 0
        val maxLength = if (edge.horizontal) maxWidth else maxHeight
        val length = if (prefs.fullWidth) maxLength else (itemLength * totalItems.coerceIn(1, prefs.maxItems) +
            (prefs.padding * 2).dp + 48.dp * hoverProgress).coerceAtMost(maxLength)
        val position = ((maxLength - length) * prefs.alignment).coerceAtLeast(0.dp)
        val rail = if (edge.horizontal) Modifier.offset(x = position).width(length).fillMaxHeight()
            else Modifier.offset(y = position).height(length).fillMaxWidth()
        val handle = if (edge.horizontal) Modifier.offset(x = (maxWidth - 48.dp).coerceAtLeast(0.dp) * prefs.alignment).size(48.dp).fillMaxHeight()
            else Modifier.offset(y = (maxHeight - 48.dp).coerceAtLeast(0.dp) * prefs.alignment).size(48.dp).fillMaxWidth()
        val enterSlide = if (edge.horizontal) slideInVertically(tween(170)) { it * edge.outward }
            else slideInHorizontally(tween(170)) { it * edge.outward }
        val exitSlide = if (edge.horizontal) slideOutVertically(tween(160)) { it * edge.outward }
            else slideOutHorizontally(tween(160)) { it * edge.outward }

        CompositionLocalProvider(LocalContentColor provides surfaceContent(theme)) {
            AnimatedVisibility(visible = !hidden, modifier = rail,
                enter = if (animations) enterSlide + fadeIn(tween(170)) else EnterTransition.None,
                exit = if (animations) exitSlide + fadeOut(tween(160)) else ExitTransition.None) {
                val tray = Modifier.fillMaxSize().clip(shape).then(dockTouch)
                    .background(surfaceColor(theme, accent)).border(1.dp, accent.copy(alpha = .7f * hoverProgress), shape)
                    .then(if (!prefs.preventChanges && !hidden) Modifier.appDropTarget(AppDropTarget.Area(LayoutArea.DOCK), 1) else Modifier)
                val content: LazyListScope.() -> Unit = {
                    val grid = GridPrefs(iconScale = prefs.iconScale, labels = prefs.labels, textScale = .9f)
                    val extent = if (edge.horizontal) Modifier.width(itemLength).fillMaxHeight() else Modifier.height(itemLength).fillMaxWidth()
                    val allAppsButton = @Composable {
                        IconButton(onClick = { actions.navigate(Screen.APPS) }, modifier = extent) {
                            Icon(Icons.Rounded.Apps, "All applications")
                        }
                    }
                    if (prefs.allApps && prefs.allAppsLeft) item(key = "all-apps") { allAppsButton() }
                    itemsIndexed(dockRows, key = { row, key -> key?.let { "entry:$it" } ?: "empty:$row" }) { index, key ->
                        Box(if (animations) extent.animateItem(fadeInSpec = null, fadeOutSpec = null) else extent) {
                            if (key != null) WorkspaceEntry(key, "dock", state, apps, repository, grid, badges, actions, Modifier.fillMaxSize())
                            if (!prefs.preventChanges && !hidden && showInsertion) {
                                val nextKey = nextKeys[index]
                                DockInsertion(edge.horizontal, true, key ?: nextKey, target, accent, showMarker = key != null)
                                DockInsertion(edge.horizontal, false, nextKey, target, accent, showMarker = nextKey == null)
                            }
                        }
                    }
                    if (prefs.allApps && !prefs.allAppsLeft) item(key = "all-apps") { allAppsButton() }
                    if (totalItems == 0) item(key = "empty-dock") {
                        IconButton(onClick = { actions.navigate(Screen.APPS) }, modifier = extent) { Icon(Icons.Rounded.Add, "Add apps to dock") }
                    }
                }
                if (edge.horizontal) LazyRow(tray, state = dockScroll, contentPadding = PaddingValues(horizontal = prefs.padding.dp), content = content)
                else LazyColumn(tray, state = dockScroll, contentPadding = PaddingValues(vertical = prefs.padding.dp), content = content)
            }
            if (hiddenByClock && hidden) {
                Box(rail) {
                    val touchStrip = if (edge.horizontal) Modifier.fillMaxWidth().height(24.dp)
                        else Modifier.fillMaxHeight().width(24.dp)
                    Box(touchStrip.align(edge.alignment).pointerInput(edge) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val up = waitForUpOrCancellation()
                            if (up != null && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                                up.consume()
                                revealDock()
                            }
                        }
                    })
                }
                IconButton(onClick = revealDock, modifier = handle) {
                    Icon(when (edge) {
                        DockEdge.TOP -> Icons.Rounded.ExpandMore
                        DockEdge.BOTTOM -> Icons.Rounded.ExpandLess
                        DockEdge.LEFT -> Icons.Rounded.ChevronRight
                        DockEdge.RIGHT -> Icons.Rounded.ChevronLeft
                    }, "Show dock")
                }
            }
        }
    }
}

@Composable
private fun BoxScope.DockInsertion(horizontal: Boolean, leading: Boolean, before: String?, hovered: AppDropTarget?,
    color: Color, showMarker: Boolean) {
    val target = AppDropTarget.Area(LayoutArea.DOCK, before, insertBefore = true)
    val bounds = if (horizontal) Modifier.fillMaxWidth(.24f).fillMaxHeight()
        .align(if (leading) Alignment.CenterStart else Alignment.CenterEnd)
    else Modifier.fillMaxHeight(.24f).fillMaxWidth().align(if (leading) Alignment.TopCenter else Alignment.BottomCenter)
    Box(bounds.appDropTarget(target, priority = 6)) {
        if (showMarker && hovered == target) {
            val marker = if (horizontal) Modifier.width(3.dp).fillMaxHeight(.72f)
                .align(if (leading) Alignment.CenterStart else Alignment.CenterEnd)
            else Modifier.height(3.dp).fillMaxWidth(.72f).align(if (leading) Alignment.TopCenter else Alignment.BottomCenter)
            Box(marker.background(color, RoundedCornerShape(2.dp)))
        }
    }
}
