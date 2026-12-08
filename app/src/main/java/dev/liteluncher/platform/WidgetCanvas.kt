package dev.liteluncher.platform

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Outline
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import dev.liteluncher.data.DesktopPrefs
import dev.liteluncher.data.WidgetItem
import dev.liteluncher.data.borderPaddingDp
import kotlin.math.roundToInt

@Composable
fun WidgetCanvas(
    controller: WidgetController,
    prefs: DesktopPrefs,
    widgets: List<WidgetItem>,
    onChange: (List<WidgetItem>) -> Unit,
    modifier: Modifier = Modifier,
    onWidgetDeleted: ((WidgetItem) -> Unit)? = null,
    onCanvasBounds: (Rect) -> Unit = {},
    blocked: List<WidgetItem> = emptyList(),
    isActive: Boolean = true,
    placeholderOverflow: (@Composable ColumnScope.() -> Unit)? = null,
    overlay: @Composable BoxWithConstraintsScope.() -> Unit = {}
) {
    val resizeColor = MaterialTheme.colorScheme.primary
    val columns = prefs.columns.coerceIn(1, 24)
    val rows = prefs.rows.coerceIn(1, 32)
    val layout = remember(widgets, columns, rows, blocked) { WidgetGrid.arrange(widgets, columns, rows, blocked) }
    val arranged = remember(widgets, layout) {
        val byId = layout.placed.associateBy { it.id }
        widgets.distinctBy { it.id }.map { byId[it.id] ?: it }
    }
    val currentItems by rememberUpdatedState(arranged)
    val currentChange by rememberUpdatedState(onChange)
    val refreshes by controller.refreshes.collectAsState()
    val providerChanges by controller.providerChanges.collectAsState()
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    var contextMenuWidget by remember(isActive) { mutableStateOf<Int?>(null) }
    var resizingWidgetId by remember(isActive) { mutableStateOf<Int?>(null) }
    var draft by remember(isActive) { mutableStateOf<WidgetItem?>(null) }

    LaunchedEffect(widgets, arranged) {
        if (arranged != widgets) currentChange(arranged)
        if (widgets.none { it.id == resizingWidgetId }) { resizingWidgetId = null; draft = null }
        if (widgets.none { it.id == contextMenuWidget }) contextMenuWidget = null
    }
    LaunchedEffect(prefs.preventChanges) {
        if (prefs.preventChanges) { resizingWidgetId = null; draft = null; contextMenuWidget = null }
    }
    BackHandler(isActive && resizingWidgetId != null) { resizingWidgetId = null; draft = null }

    fun remove(item: WidgetItem) {
        currentChange(currentItems.filterNot { it.id == item.id })
        // Keep the Android binding alive for the caller's Undo window.
        if (onWidgetDeleted != null) onWidgetDeleted(item) else controller.remove(item.id)
        contextMenuWidget = null
        resizingWidgetId = null
        draft = null
    }

    fun moveToPage(item: WidgetItem, page: Int) {
        val moved = controller.moveToPage(item, page)
        if (moved == null) SystemActions.error(context, "There is no room for this widget on that page.")
        else currentChange(currentItems.map { if (it.id == item.id) moved else it })
        contextMenuWidget = null
    }

    val padding = if (prefs.grid.borderPadding == "Default") prefs.padding else prefs.grid.borderPaddingDp
    Column(modifier.fillMaxSize().padding(padding.coerceIn(0, 64).dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).onGloballyPositioned { onCanvasBounds(it.boundsInRoot()) }) {
            val canvasHeight = if (constraints.hasBoundedHeight) maxHeight else 640.dp
            val canvasWidth = if (constraints.hasBoundedWidth) maxWidth else 360.dp
            val cellWidth = canvasWidth / columns
            val cellHeight = canvasHeight / rows
            val gutter = if (prefs.widgetPadding) 8.dp else 0.dp
            if (isActive) SideEffect { controller.syncGeometry(prefs, canvasWidth.value, canvasHeight.value) }
            overlay()
            if (layout.overflow.isNotEmpty() || placeholderOverflow != null) Column(Modifier.align(Alignment.TopCenter).zIndex(1f).fillMaxWidth()
                .heightIn(max = 144.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = .92f))
                .verticalScroll(rememberScrollState())) {
                Text("Some widgets do not fit this grid. Increase the grid or free space.", style = MaterialTheme.typography.bodySmall)
                layout.overflow.forEach { item ->
                    Box {
                        TextButton(onClick = { contextMenuWidget = item.id }) { Text("Manage widget ${item.id}") }
                        WidgetContextMenu(contextMenuWidget == item.id, !prefs.preventChanges, !prefs.preventChanges, {
                            val info = controller.provider(item.id)
                            val minimum = info?.let { controller.minimumSpan(it) } ?: return@WidgetContextMenu
                            val smaller = item.copy(columns = minimum.first, rows = minimum.second, column = 0, row = 0)
                            val candidate = WidgetGrid.place(smaller, layout.placed + blocked, columns, rows)
                            if (candidate != null) currentChange(currentItems.map { if (it.id == item.id) candidate else it })
                            else SystemActions.error(context, "There is no room for this widget at its minimum size.")
                            contextMenuWidget = null
                        }, { controller.refresh(item.id); contextMenuWidget = null }, { remove(item) }, { contextMenuWidget = null },
                            onPreviousPage = if (item.page > 0) ({ moveToPage(item, item.page - 1) }) else null,
                            onNextPage = if (item.page + 1 < prefs.pageCount) ({ moveToPage(item, item.page + 1) }) else null
                        )
                    }
                }
                placeholderOverflow?.invoke(this)
            }

            // Behind the widgets, so dismissing the selection cannot swallow the handles.
            if (resizingWidgetId != null) {
                Box(Modifier.fillMaxSize().clickable { resizingWidgetId = null; draft = null })
            }
            layout.placed.forEach { saved ->
                key(saved.id, refreshes[saved.id] ?: 0) {
                    val item = draft?.takeIf { it.id == saved.id } ?: saved
                    val isResizing = resizingWidgetId == item.id
                    val itemWidth = (cellWidth * item.columns - gutter * 2).coerceAtLeast(1.dp)
                    val itemHeight = (cellHeight * item.rows - gutter * 2).coerceAtLeast(1.dp)
                    val onEdit = { if (isActive) contextMenuWidget = saved.id }
                    val radius = (if (prefs.rounded) prefs.cornerRadius.coerceIn(0, 96) else 0).dp
                    val leftStep = if (layoutDirection == LayoutDirection.Ltr) -1 else 1

                    Box(Modifier.offset(cellWidth * item.column + gutter, cellHeight * item.row + gutter)
                        .width(itemWidth).height(itemHeight)) {
                        AndroidView(
                            factory = { context -> HostedWidgetFrame(context, controller, item.id, providerChanges, onEdit) },
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(radius))
                                .then(if (isResizing) Modifier.border(BorderStroke(2.dp, resizeColor), RoundedCornerShape(radius)) else Modifier)
                                .semantics {
                                    customActions = listOf(CustomAccessibilityAction("Edit widget") { onEdit(); true }) +
                                        if (prefs.preventChanges) emptyList() else listOf(
                                            "Move left" to item.copy(column = item.column + leftStep),
                                            "Move right" to item.copy(column = item.column - leftStep),
                                            "Move up" to item.copy(row = item.row - 1),
                                            "Move down" to item.copy(row = item.row + 1),
                                            "Widen" to item.copy(columns = item.columns + 1),
                                            "Narrow" to item.copy(columns = item.columns - 1),
                                            "Make taller" to item.copy(rows = item.rows + 1),
                                            "Make shorter" to item.copy(rows = item.rows - 1)
                                        ).map { (label, candidate) -> CustomAccessibilityAction(label) {
                                            val info = controller.provider(item.id)
                                            val min = info?.let { controller.minimumSpan(it) } ?: (1 to 1)
                                            val max = info?.let { controller.maximumSpan(it) } ?: (columns to rows)
                                            val horizontal = candidate.columns != item.columns
                                            val vertical = candidate.rows != item.rows
                                            val mode = info?.resizeMode ?: AppWidgetProviderInfo.RESIZE_NONE
                                            val valid = candidate.columns in min.first..max.first && candidate.rows in min.second..max.second &&
                                                (!horizontal || mode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0) &&
                                                (!vertical || mode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0) &&
                                                WidgetGrid.fits(candidate, layout.placed + blocked, columns, rows)
                                            if (valid) currentChange(currentItems.map { if (it.id == item.id) candidate else it })
                                            valid
                                        } }
                                },
                            onRelease = { it.release() }, onReset = null,
                            update = { frame ->
                                frame.reconnect(controller, item.id, providerChanges, onEdit)
                                val committedWidth = (cellWidth * saved.columns - gutter * 2).value.roundToInt().coerceAtLeast(1)
                                val committedHeight = (cellHeight * saved.rows - gutter * 2).value.roundToInt().coerceAtLeast(1)
                                frame.updateSize(committedWidth, committedHeight, radius.value, onEdit)
                            }
                        )
                        WidgetContextMenu(contextMenuWidget == item.id,
                            !prefs.preventChanges, !prefs.preventChanges,
                            { resizingWidgetId = item.id; contextMenuWidget = null },
                            { controller.refresh(item.id); contextMenuWidget = null }, { remove(item) }, { contextMenuWidget = null },
                            onPreviousPage = if (item.page > 0) ({ moveToPage(item, item.page - 1) }) else null,
                            onNextPage = if (item.page + 1 < prefs.pageCount) ({ moveToPage(item, item.page + 1) }) else null)

                        if (isResizing) {
                            val provider = remember(controller, item.id, providerChanges, configuration) { controller.provider(item.id) }
                            val resizeMode = provider?.resizeMode ?: AppWidgetProviderInfo.RESIZE_NONE
                            val minSpan = remember(controller, provider, cellWidth, cellHeight, prefs.widgetPadding) {
                                provider?.let { controller.minimumSpan(it, cellWidth.value, cellHeight.value) } ?: (1 to 1)
                            }
                            val maxSpan = remember(controller, provider, columns, rows, cellWidth, cellHeight) {
                                provider?.let { controller.maximumSpan(it, cellWidth.value, cellHeight.value, columns, rows) }
                                    ?: (columns to rows)
                            }
                            // Capture the drag on top of the native widget; ordinary widget touches stay native outside edit mode.
                            Box(Modifier.fillMaxSize().widgetGridDrag(item, cellWidth.value, cellHeight.value, layoutDirection,
                                onPreview = { origin, delta ->
                                    val candidate = origin.copy(
                                        column = (origin.column + delta.first).coerceIn(0, columns - origin.columns),
                                        row = (origin.row + delta.second).coerceIn(0, rows - origin.rows))
                                    if (WidgetGrid.fits(candidate, layout.placed + blocked, columns, rows)) draft = candidate
                                }, onCommit = {
                                    draft?.let { changed -> currentChange(currentItems.map { if (it.id == changed.id) changed else it }) }
                                    draft = null
                                }, onCancel = { draft = null }))
                            ResizeEdge.entries.filter { edge ->
                                val axis = if (edge == ResizeEdge.LEFT || edge == ResizeEdge.RIGHT)
                                    AppWidgetProviderInfo.RESIZE_HORIZONTAL else AppWidgetProviderInfo.RESIZE_VERTICAL
                                resizeMode and axis != 0
                            }.forEach { edge ->
                                val horizontal = edge == ResizeEdge.TOP || edge == ResizeEdge.BOTTOM
                                val alignment = when (edge) {
                                    ResizeEdge.TOP -> Alignment.TopCenter
                                    ResizeEdge.BOTTOM -> Alignment.BottomCenter
                                    ResizeEdge.LEFT -> Alignment.CenterStart
                                    ResizeEdge.RIGHT -> Alignment.CenterEnd
                                }
                                Box(Modifier.align(alignment)
                                    .offset(x = when (edge) { ResizeEdge.LEFT -> (-16).dp; ResizeEdge.RIGHT -> 16.dp; else -> 0.dp },
                                        y = when (edge) { ResizeEdge.TOP -> (-16).dp; ResizeEdge.BOTTOM -> 16.dp; else -> 0.dp })
                                    .size(32.dp)
                                    .widgetGridDrag(item, cellWidth.value, cellHeight.value, layoutDirection,
                                        onPreview = { origin, delta ->
                                            val candidate = resizeWidget(origin, edge, delta, minSpan, maxSpan, columns, rows)
                                            if (candidate != null && WidgetGrid.fits(candidate, layout.placed + blocked, columns, rows)) draft = candidate
                                        }, onCommit = {
                                            draft?.let { changed -> currentChange(currentItems.map { if (it.id == changed.id) changed else it }) }
                                            draft = null
                                        }, onCancel = { draft = null }),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(Modifier.size(if (horizontal) 18.dp else 6.dp, if (horizontal) 6.dp else 18.dp)
                                        .background(resizeColor, RoundedCornerShape(4.dp)))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class ResizeEdge { TOP, BOTTOM, LEFT, RIGHT }

private fun resizeWidget(
    origin: WidgetItem, edge: ResizeEdge, delta: Pair<Int, Int>,
    minimum: Pair<Int, Int>, maximum: Pair<Int, Int>, columns: Int, rows: Int
): WidgetItem? {
    val left = if (edge == ResizeEdge.LEFT) origin.column + delta.first else origin.column
    val top = if (edge == ResizeEdge.TOP) origin.row + delta.second else origin.row
    val right = origin.column + origin.columns + if (edge == ResizeEdge.RIGHT) delta.first else 0
    val bottom = origin.row + origin.rows + if (edge == ResizeEdge.BOTTOM) delta.second else 0
    if (left < 0 || top < 0 || right > columns || bottom > rows ||
        right - left !in minimum.first..maximum.first || bottom - top !in minimum.second..maximum.second) return null
    return origin.copy(column = left, row = top, columns = right - left, rows = bottom - top)
}

@Composable
private fun Modifier.widgetGridDrag(
    item: WidgetItem, cellWidthDp: Float, cellHeightDp: Float, layoutDirection: androidx.compose.ui.unit.LayoutDirection,
    onPreview: (WidgetItem, Pair<Int, Int>) -> Unit, onCommit: () -> Unit, onCancel: () -> Unit
): Modifier {
    val latestItem by rememberUpdatedState(item)
    val preview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    val cancel by rememberUpdatedState(onCancel)
    return pointerInput(item.id, cellWidthDp, cellHeightDp, layoutDirection) {
        if (cellWidthDp <= 0f || cellHeightDp <= 0f) return@pointerInput
        var origin = latestItem
        var distance = Offset.Zero
        var dragging = false
        try {
            detectDragGestures(
                onDragStart = {
                    origin = latestItem
                    distance = Offset.Zero
                    dragging = true
                },
                onDragEnd = { dragging = false; commit() },
                onDragCancel = { dragging = false; cancel() },
                onDrag = { change, amount ->
                    change.consume()
                    distance += amount
                    val horizontalDistance = if (layoutDirection == LayoutDirection.Rtl) -distance.x else distance.x
                    preview(origin, (horizontalDistance / (cellWidthDp * density)).roundToInt() to
                        (distance.y / (cellHeightDp * density)).roundToInt())
                }
            )
        } finally {
            if (dragging) cancel()
        }
    }
}

@Composable
private fun WidgetContextMenu(
    expanded: Boolean, canEdit: Boolean, canRemove: Boolean,
    onResize: () -> Unit, onRefresh: () -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit,
    onPreviousPage: (() -> Unit)? = null, onNextPage: (() -> Unit)? = null
) {
    DropdownMenu(expanded, onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        DropdownMenuItem(text = { Text("Move / resize") }, onClick = onResize, enabled = canEdit,
            modifier = Modifier.height(40.dp), leadingIcon = { Icon(Icons.Rounded.AspectRatio, null) })
        DropdownMenuItem(text = { Text("Refresh") }, onClick = onRefresh,
            modifier = Modifier.height(40.dp), leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
        onPreviousPage?.let { action -> DropdownMenuItem(text = { Text("Move to previous page") }, onClick = action, enabled = canEdit,
            modifier = Modifier.height(40.dp), leadingIcon = { Icon(Icons.Rounded.ChevronLeft, null) }) }
        onNextPage?.let { action -> DropdownMenuItem(text = { Text("Move to next page") }, onClick = action, enabled = canEdit,
            modifier = Modifier.height(40.dp), leadingIcon = { Icon(Icons.Rounded.ChevronRight, null) }) }
        DropdownMenuItem(text = { Text("Remove") }, onClick = onRemove, enabled = canRemove,
            modifier = Modifier.height(40.dp), leadingIcon = { Icon(Icons.Rounded.Close, null) })
    }
}

private class HostedWidgetFrame(
    context: Context,
    controller: WidgetController,
    id: Int,
    providerRevision: Int,
    onEdit: () -> Unit
) : FrameLayout(context) {
    private var widget = controller.createView(context, id, onEdit)
    private var lastProviderRevision = providerRevision
    private var lastWidth = 0
    private var lastHeight = 0
    private var cornerRadius = 0f

    init {
        clipChildren = true
        clipToPadding = true
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
            }
        }
        if (widget != null) {
            addView(widget, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        } else {
            addView(TextView(context).apply {
                text = "Widget unavailable\nHold to manage"
                gravity = Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                setBackgroundColor(0x66202020)
                setPadding(8, 8, 8, 8)
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            setOnLongClickListener { onEdit(); true }
        }
    }

    fun reconnect(controller: WidgetController, id: Int, revision: Int, onEdit: () -> Unit) {
        if (lastProviderRevision == revision) return
        lastProviderRevision = revision
        if (widget != null) return
        val restored = controller.createView(context, id, onEdit) ?: return
        widget = restored
        removeAllViews()
        setOnLongClickListener(null)
        addView(restored, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        lastWidth = 0
        lastHeight = 0
    }

    fun updateSize(widthDp: Int, heightDp: Int, radiusDp: Float, onEdit: () -> Unit) {
        val hosted = widget
        (hosted as? LauncherWidgetHostView)?.edit = onEdit
        if (hosted == null) setOnLongClickListener { onEdit(); true }
        val radiusPx = radiusDp * resources.displayMetrics.density
        if (radiusPx != cornerRadius) {
            cornerRadius = radiusPx
            invalidateOutline()
        }
        if (hosted != null && (lastWidth != widthDp || lastHeight != heightDp)) {
            @Suppress("DEPRECATION")
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    hosted.updateAppWidgetSize(Bundle(), listOf(SizeF(widthDp.toFloat(), heightDp.toFloat())))
                } else {
                    hosted.updateAppWidgetSize(Bundle(), widthDp, heightDp, widthDp, heightDp)
                }
            }.onSuccess {
                lastWidth = widthDp
                lastHeight = heightDp
            }
        }
    }

    fun release() {
        (widget as? LauncherWidgetHostView)?.edit = null
        setOnLongClickListener(null)
        removeAllViews()
    }
}
