@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.liteluncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.liteluncher.data.*
import dev.liteluncher.platform.AppEntry
import dev.liteluncher.platform.AppsRepository
import kotlin.math.roundToInt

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
    private var start = Offset.Zero
    private var slop = 0f
    val regions = mutableStateMapOf<Any, AppDropRegion>()
    val dismissedFolders = mutableStateListOf<String>()
    val hovered by derivedStateOf {
        if (active == null) null else {
            var best: AppDropRegion? = null
            val point = position
            for (region in regions.values) {
                if (region.priority <= (best?.priority ?: Int.MIN_VALUE) || !region.bounds.contains(point)) continue
                val folder = region.target as? AppDropTarget.Folder
                if (folder == null || folder.id !in dismissedFolders) best = region
            }
            best
        }
    }

    fun begin(app: AppEntry, source: LayoutArea?, token: Any, point: Offset, touchSlop: Float, folderId: String?, movingFolderId: String? = null, desktopPage: Int? = null) {
        start = point
        position = point
        slop = touchSlop
        dismissedFolders.clear()
        held = DraggedApp(app, source, token, folderId, movingFolderId, desktopPage)
        active = null
    }

    fun move(amount: Offset) {
        val item = held ?: return
        position += amount
        if (active == null && (position - start).getDistance() > slop) {
            active = item
            onDragStart()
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

    fun cancel(token: Any? = null) {
        if (token == null || held?.token === token) {
            held = null
            active = null
        }
    }
}

internal val LocalAppDrag = staticCompositionLocalOf<AppDragController?> { null }

// The launcher remains in the pointer hit path when navigation removes the source icon.
internal fun Modifier.appDragInput(drag: AppDragController): Modifier = pointerInput(drag) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) drag.cancel()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (drag.isHolding) {
                    drag.move(change.position - change.previousPosition)
                    if (!change.pressed) drag.finish()
                    change.consume()
                }
            } while (event.changes.any { it.pressed })
        } finally {
            drag.cancel()
        }
    }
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
    val token = remember(app.key, area, folderId, desktopPage) { Any() }
    val bounds = remember { mutableStateOf(Rect.Zero) }
    val origin = remember { mutableStateOf(Offset.Zero) }
    val menu by rememberUpdatedState(onMenu)
    val anchorBounds by rememberUpdatedState(menuBounds)
    val click by rememberUpdatedState(onClick)
    val feedback = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // Menu placement follows the visible icon; drag coordinates still use the full tile.
    val showMenu: () -> Unit = {
        drag.menuAnchor = anchorBounds?.invoke()?.takeUnless { it.isEmpty } ?: bounds.value
        menu?.invoke()
    }
    if (!enabled) return onGloballyPositioned { bounds.value = it.boundsInRoot() }
        .combinedClickable(onClick = onClick ?: {}, onLongClick = if (onMenu != null) showMenu else null)
    val target: AppDropTarget? = if (movingFolderId != null) AppDropTarget.Folder(movingFolderId, area = area, desktopPage = desktopPage)
        else if (folderId != null) AppDropTarget.Folder(folderId, app.key) else area?.let { AppDropTarget.Area(it, app.key) }
    val folderTarget = if (movingFolderId == null && folderId == null && area != null && area != LayoutArea.FAVORITES && area != LayoutArea.DOCK)
        AppDropTarget.CreateFolder(area, app.key) else null
    return then(if (target != null) Modifier.appDropTarget(target, if (folderId != null) 5 else 4) else Modifier)
        .then(if (folderTarget != null) Modifier.appDropTarget(folderTarget, 5, centerOnly = true) else Modifier)
        .onGloballyPositioned {
            origin.value = it.positionInRoot()
            bounds.value = it.boundsInRoot()
        }
        .alpha(if (drag.active?.token === token) .3f else 1f)
        .then(if (drag.active?.app?.key != app.key && drag.active != null &&
            (target != null && drag.hovered?.target == target || folderTarget != null && drag.hovered?.target == folderTarget))
            Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .2f), RoundedCornerShape(16.dp)) else Modifier)
        .then(if (onClick != null) Modifier
            .graphicsLayer {
                val scale = if (pressed) .94f else 1f
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = interactionSource, indication = null) { click?.invoke() }
        else Modifier)
        .semantics { if (onMenu != null) onLongClick(label = "App actions") { showMenu(); true } }
        .pointerInput(drag, token) {
            detectDragGesturesAfterLongPress(
                onDragStart = { point ->
                    feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                    drag.begin(app, area, token, origin.value + point, viewConfiguration.touchSlop, folderId, movingFolderId, desktopPage)
                    showMenu()
                },
                // The root owns movement and completion, including after this icon is disposed.
                onDragEnd = {},
                onDragCancel = {},
                onDrag = { change, _ -> change.consume() }
            )
        }
}

@Composable
internal fun AppDragOverlay(drag: AppDragController, state: LauncherState, repository: AppsRepository) {
    val active = drag.active ?: return
    val halfIcon = with(LocalDensity.current) { 28.dp.roundToPx() }
    val folder = state.folders.find { it.id == active.movingFolderId }
    if (folder != null) {
        Icon(androidx.compose.material.icons.Icons.Rounded.Folder, folder.name, Modifier.offset {
            IntOffset(drag.position.x.roundToInt() - halfIcon, drag.position.y.roundToInt() - halfIcon)
        }.size(56.dp))
        return
    }
    AppIcon(active.app, repository, state, 56, Modifier.offset {
        IntOffset(drag.position.x.roundToInt() - halfIcon, drag.position.y.roundToInt() - halfIcon)
    }.clearAndSetSemantics {})
}
