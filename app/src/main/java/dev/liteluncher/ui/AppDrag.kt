@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.liteluncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.liteluncher.data.*
import dev.liteluncher.platform.AppEntry
import dev.liteluncher.platform.AppsRepository
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal data class DraggedApp(val app: AppEntry, val source: LayoutArea?, val token: Any, val folderId: String?, val movingFolderId: String? = null, val desktopPage: Int? = null)
internal data class AppDropRegion(val bounds: Rect, val target: AppDropTarget, val priority: Int)

internal class AppDragController(private val onDragStart: () -> Unit, private val onDrop: (DraggedApp, AppDropTarget) -> Unit) {
    var active by mutableStateOf<DraggedApp?>(null)
        private set
    var position by mutableStateOf(Offset.Zero)
        private set
    var menuAnchor by mutableStateOf(Rect.Zero)
    private var held: DraggedApp? = null
    val isHolding: Boolean get() = held != null
    private var primaryPointer: PointerId? = null
    var ownsSequence = false
        private set
    private var readyToDrag = false
    private var movement = Offset.Zero
    private var slop = 0f
    val regions = mutableStateMapOf<Any, AppDropRegion>()
    val dismissedFolders = mutableStateListOf<String>()
    var navigationZone by mutableStateOf<Rect?>(null)
    val hovered by derivedStateOf {
        val item = active
        if (item == null || navigationZone?.contains(position) == true) null else {
            var best: AppDropRegion? = null
            val point = position
            for (region in regions.values) {
                if (region.priority <= (best?.priority ?: Int.MIN_VALUE) || !region.bounds.contains(point)) continue
                if (item.movingFolderId != null && region.target is AppDropTarget.CreateFolder) continue
                val folder = region.target as? AppDropTarget.Folder
                if (folder == null || folder.id !in dismissedFolders) best = region
            }
            best
        }
    }

    fun trackPointer(id: PointerId) {
        primaryPointer = id
        ownsSequence = false
    }

    fun begin(item: DraggedApp, pointerId: PointerId, touchSlop: Float, waitForMenu: Boolean): Boolean {
        if (pointerId != primaryPointer) return false
        readyToDrag = !waitForMenu
        movement = Offset.Zero
        slop = touchSlop
        dismissedFolders.clear()
        held = item
        active = null
        ownsSequence = true
        return true
    }

    fun onMenuPositioned() {
        if (held != null) readyToDrag = true
    }

    fun move(point: Offset, amount: Offset) {
        val item = held ?: return
        if (!readyToDrag) return
        if (active == null) {
            movement += amount
            if (movement.getDistance() <= slop) return
            position = point
            active = item
            onDragStart()
        } else {
            position = point
        }
        val sourceFolder = item.folderId
        if (active != null && sourceFolder != null && sourceFolder !in dismissedFolders) {
            val container = regions.values.firstOrNull {
                it.priority == 4 && (it.target as? AppDropTarget.Folder)?.id == sourceFolder
            }
            if (container != null && !container.bounds.contains(position)) dismissedFolders.add(sourceFolder)
        }
    }

    fun finish() {
        val item = held ?: return
        val target = if (active != null) hovered?.target else null
        cancel()
        if (target != null) onDrop(item, target)
    }

    fun cancel() {
        primaryPointer = null
        held = null
        active = null
    }
}

internal val LocalAppDrag = staticCompositionLocalOf<AppDragController?> { null }

// The launcher remains in the pointer hit path when navigation removes the source icon.
internal fun Modifier.appDragInput(drag: AppDragController): Modifier = pointerInput(drag) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        drag.trackPointer(down.id)
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) {
                    drag.cancel()
                } else if (drag.isHolding) {
                    if (change.pressed || drag.active != null) drag.move(change.position, change.position - change.previousPosition)
                    if (!change.pressed) drag.finish()
                }
                if (drag.ownsSequence) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        } finally {
            drag.cancel()
        }
    }
}

internal suspend fun AwaitPointerEventScope.awaitSinglePointerLongPress(down: PointerInputChange): PointerInputChange? {
    if (currentEvent.changes.count { it.pressed } != 1) return null
    var latest = down
    val interrupted = withTimeoutOrNull<Unit>(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val change = awaitPointerEvent().changes.singleOrNull() ?: return@withTimeoutOrNull
            if (change.id != down.id || !change.pressed || change.isConsumed ||
                change.isOutOfBounds(size, extendedTouchPadding) ||
                (change.position - down.position).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull
            if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return@withTimeoutOrNull
            latest = change
        }
    }
    return latest.takeIf { interrupted == null }
}

@Composable
internal fun Modifier.appDropTarget(target: AppDropTarget, priority: Int = 0, centerOnly: Boolean = false): Modifier {
    val drag = LocalAppDrag.current ?: return this
    val token = remember(drag) { Any() }
    var positionedBounds by remember(drag) { mutableStateOf<Rect?>(null) }
    DisposableEffect(drag, token) { onDispose { drag.regions.remove(token) } }
    fun publish(bounds: Rect) {
        val hitBounds = if (centerOnly) Rect(
            bounds.left + bounds.width * .25f, bounds.top + bounds.height * .25f,
            bounds.right - bounds.width * .25f, bounds.bottom - bounds.height * .25f
        ) else bounds
        drag.regions[token] = AppDropRegion(hitBounds, target, priority)
    }
    SideEffect { positionedBounds?.let(::publish) }
    return onGloballyPositioned {
        val bounds = it.boundsInRoot()
        positionedBounds = bounds
        publish(bounds)
    }
}

@Composable
internal fun Modifier.appIconGestures(
    app: AppEntry, area: LayoutArea?, enabled: Boolean,
    onClick: (() -> Unit)?, onMenu: (() -> Unit)?, folderId: String? = null, movingFolderId: String? = null, desktopPage: Int? = null,
    menuBounds: (() -> Rect)? = null
): Modifier {
    val drag = LocalAppDrag.current
    if (drag == null) return if (onClick == null && onMenu == null) this
        else combinedClickable(onClick = onClick ?: {}, onLongClick = onMenu)
    val token = remember(app.key, area, folderId, movingFolderId, desktopPage) { Any() }
    val bounds = remember { mutableStateOf(Rect.Zero) }
    val menu by rememberUpdatedState(onMenu)
    val anchorBounds by rememberUpdatedState(menuBounds)
    val click by rememberUpdatedState(onClick)
    val latestApp by rememberUpdatedState(app)
    val feedback = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // Anchor the menu to the visible icon when the tile includes a label or padding.
    val showMenu: () -> Unit = {
        drag.menuAnchor = anchorBounds?.invoke()?.takeUnless { it.isEmpty } ?: bounds.value
        menu?.invoke()
    }
    if (!enabled) return onGloballyPositioned { bounds.value = it.boundsInRoot() }
        .combinedClickable(onClick = onClick ?: {}, onLongClick = if (onMenu != null) showMenu else null)
    val target: AppDropTarget? = if (movingFolderId != null) AppDropTarget.Folder(movingFolderId, area = area, desktopPage = desktopPage)
        else if (folderId != null) AppDropTarget.Folder(folderId, app.key) else area?.let { AppDropTarget.Area(it, app.key) }
    val folderTarget = if (movingFolderId == null && folderId == null && area != null && area != LayoutArea.FAVORITES)
        AppDropTarget.CreateFolder(area, app.key) else null
    return then(if (target != null) Modifier.appDropTarget(target, if (folderId != null) 5 else 4) else Modifier)
        .then(if (folderTarget != null) Modifier.appDropTarget(folderTarget, 5, centerOnly = true) else Modifier)
        .onGloballyPositioned { bounds.value = it.boundsInRoot() }
        .alpha(if (drag.active?.token === token) .3f else 1f)
        .then(if (drag.active?.app?.key != app.key && drag.active != null &&
            (target != null && drag.hovered?.target == target || folderTarget != null && drag.hovered?.target == folderTarget))
            Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .2f), RoundedCornerShape(16.dp)) else Modifier)
        .pointerInput(drag, token) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val press = awaitSinglePointerLongPress(down) ?: return@awaitEachGesture
                val item = DraggedApp(latestApp, area, token, folderId, movingFolderId, desktopPage)
                val dragSlop = maxOf(viewConfiguration.touchSlop, 16.dp.toPx())
                if (drag.begin(item, press.id, dragSlop, waitForMenu = menu != null)) {
                    feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                    showMenu()
                }
            }
        }
        .then(if (onClick != null) Modifier
            .graphicsLayer {
                val scale = if (pressed) .94f else 1f
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = interactionSource, indication = null) { click?.invoke() }
        else Modifier)
        .semantics { if (onMenu != null) onLongClick(label = "App actions") { showMenu(); true } }
}

@Composable
internal fun DragScreenSwitch(drag: AppDragController, destination: Screen, navigate: (Screen) -> Unit, modifier: Modifier) {
    var switched by remember(drag) { mutableStateOf(false) }
    val inside by remember(drag) { derivedStateOf { drag.navigationZone?.contains(drag.position) == true } }
    val onNavigate by rememberUpdatedState(navigate)
    DisposableEffect(drag) { onDispose { drag.navigationZone = null } }
    LaunchedEffect(inside, destination) {
        if (!inside) switched = false
        else if (!switched) {
            delay(550)
            if (drag.active != null && inside) {
                switched = true
                onNavigate(destination)
            }
        }
    }
    Surface(modifier.onGloballyPositioned { drag.navigationZone = it.boundsInRoot() },
        color = if (inside) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large) {
        val label = if (destination == Screen.HOME) "Home" else destination.title
        Text("Hold here for $label", Modifier.widthIn(min = 172.dp).padding(horizontal = 18.dp, vertical = 10.dp), textAlign = TextAlign.Center,
            color = if (inside) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun AppDragOverlay(drag: AppDragController, state: LauncherState, repository: AppsRepository) {
    val active = drag.active ?: return
    val halfIcon = with(LocalDensity.current) { 28.dp.roundToPx() }
    val folder = state.folders.find { it.id == active.movingFolderId }
    if (folder != null) {
        Icon(androidx.compose.material.icons.Icons.Rounded.Folder, folder.name, Modifier.absoluteOffset {
            IntOffset(drag.position.x.roundToInt() - halfIcon, drag.position.y.roundToInt() - halfIcon)
        }.size(56.dp))
        return
    }
    AppIcon(active.app, repository, state, 56, Modifier.absoluteOffset {
        IntOffset(drag.position.x.roundToInt() - halfIcon, drag.position.y.roundToInt() - halfIcon)
    }.clearAndSetSemantics {})
}
