package dev.liteluncher.ui

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.graphics.drawable.toBitmap
import dev.liteluncher.data.DesktopPrefs
import dev.liteluncher.data.SurfaceTheme
import dev.liteluncher.data.WidgetItem
import dev.liteluncher.platform.WidgetController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class WidgetChoice(val provider: AppWidgetProviderInfo, val label: String)
private data class WidgetGroup(val packageName: String, val label: String, val widgets: List<WidgetChoice>)

/** Kept in the workspace's root so a held preview can continue onto the visible desktop. */
@Composable
fun WidgetPicker(
    controller: WidgetController, prefs: DesktopPrefs, page: Int, canvasBounds: Rect,
    onSelect: (AppWidgetProviderInfo, WidgetItem?) -> Unit, onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val revision by controller.providerChanges.collectAsStateWithLifecycle()
    val providers by produceState<List<WidgetGroup>?>(null, controller, context, revision) {
        value = withContext(Dispatchers.IO) {
            controller.providers().groupBy { it.provider.packageName }.map { (key, widgets) ->
                val label = runCatching {
                    context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(key, 0)).toString()
                }.getOrDefault(key)
                WidgetGroup(key, label, widgets.map { provider ->
                    WidgetChoice(provider, runCatching { provider.loadLabel(context.packageManager) }.getOrDefault(label))
                }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }))
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var collapsed by rememberSaveable(query) { mutableStateOf(emptyList<String>()) }
    val groups = remember(providers, query) {
        providers.orEmpty().mapNotNull { group ->
            val matches = if (group.label.contains(query, true)) group.widgets
                else group.widgets.filter { it.label.contains(query, true) }
            group.copy(widgets = matches).takeIf { matches.isNotEmpty() }
        }
    }
    var dragging by remember { mutableStateOf<AppWidgetProviderInfo?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var pickerBounds by remember { mutableStateOf(Rect.Zero) }
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val feedback = LocalHapticFeedback.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun placement(provider: AppWidgetProviderInfo, point: Offset, span: WidgetItem?): WidgetItem? {
        if (prefs.preventChanges || span == null || span.columns > prefs.columns || span.rows > prefs.rows ||
            canvasBounds.width <= 0 || canvasBounds.height <= 0 || !canvasBounds.contains(point)) return null
        val distance = if (rtl) canvasBounds.right - point.x else point.x - canvasBounds.left
        val column = (distance / canvasBounds.width * prefs.columns - span.columns / 2f)
            .roundToInt().coerceIn(0, prefs.columns - span.columns)
        val row = ((point.y - canvasBounds.top) / canvasBounds.height * prefs.rows - span.rows / 2f)
            .roundToInt().coerceIn(0, prefs.rows - span.rows)
        return controller.placement(AppWidgetManager.INVALID_APPWIDGET_ID, provider, span.copy(column = column, row = row, page = page))
    }
    val active = dragging
    val activeSpan = remember(active, controller, page, canvasBounds, prefs, revision) {
        active?.let { controller.placement(AppWidgetManager.INVALID_APPWIDGET_ID, it, WidgetItem(0, page = page)) }
    }
    val candidate = active?.let { placement(it, pointer, activeSpan) }
    val dropPlacement by rememberUpdatedState<(AppWidgetProviderInfo, Offset) -> WidgetItem?> { provider, point ->
        val span = controller.placement(AppWidgetManager.INVALID_APPWIDGET_ID, provider, WidgetItem(0, page = page))
        placement(provider, point, span)
    }
    val latestSelect by rememberUpdatedState(onSelect)
    BackHandler { if (dragging != null) dragging = null else onDismiss() }

    Box(Modifier.fillMaxSize().onGloballyPositioned { pickerBounds = it.boundsInRoot() }) {
        // Keep the list composed while dragging so its pointer handler keeps the held finger.
        Column(Modifier.fillMaxSize().alpha(if (active == null) 1f else 0f)
            .background(MaterialTheme.colorScheme.background).clickable {}
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close widgets", tint = MaterialTheme.colorScheme.onSurface) }
                Box(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    LauncherSearchField(query, { query = it }, "Search widgets", {}, null, SurfaceTheme.GLASS)
                }
            }
            if (providers == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            } else if (groups.isEmpty()) Text("No widgets found", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
            else LazyColumn(Modifier.weight(1f)) {
                groups.forEach { (key, label, widgets) ->
                    val open = if (query.isNotBlank()) key !in collapsed else expanded == key
                    item(key = "group:$key", contentType = "header") {
                        Row(Modifier.fillMaxWidth().clickable {
                            if (query.isNotBlank()) collapsed = if (open) collapsed + key else collapsed - key
                            else expanded = if (open) null else key
                        }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            WidgetPreview(widgets.first().provider, true, Modifier.size(32.dp))
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                                Text("${widgets.size} widget${if (widgets.size == 1) "" else "s"}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (open) {
                        items(widgets, key = { "widget:${it.provider.provider.flattenToString()}" }, contentType = { "widget" }) { (provider, name) ->
                            var origin by remember(provider.provider) { mutableStateOf(Offset.Zero) }
                            val span = remember(controller, provider, page, canvasBounds, prefs, revision) {
                                controller.placement(AppWidgetManager.INVALID_APPWIDGET_ID, provider, WidgetItem(0, page = page))
                            }
                            Surface(Modifier.fillMaxWidth().padding(start = 20.dp, bottom = 6.dp)
                                .onGloballyPositioned { origin = it.positionInRoot() }
                                .clickable { keyboard?.hide(); onSelect(provider, null) }
                                .pointerInput(provider.provider, page) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val press = awaitSinglePointerLongPress(down) ?: return@awaitEachGesture
                                        val start = origin + press.position
                                        feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                        var started = false
                                        try {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.singleOrNull()
                                                if (change == null || change.id != press.id || change.isConsumed) {
                                                    event.changes.forEach { it.consume() }
                                                    break
                                                }
                                                change.consume()
                                                if (started && dragging !== provider) break
                                                val point = origin + change.position
                                                if (!change.pressed) {
                                                    if (dragging === provider) {
                                                        dropPlacement(provider, point)?.let { latestSelect(provider, it) }
                                                    }
                                                    break
                                                }
                                                if (!started && (point - start).getDistance() > viewConfiguration.touchSlop) {
                                                    started = true
                                                    keyboard?.hide()
                                                    dragging = provider
                                                }
                                                pointer = point
                                            }
                                        } finally {
                                            if (dragging === provider) dragging = null
                                        }
                                    }
                                },
                                color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                                Column(Modifier.padding(10.dp)) {
                                    WidgetPreview(provider, false, Modifier.fillMaxWidth().height(96.dp))
                                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(name, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                        Text(span?.let { "${it.columns} × ${it.rows}" } ?: "No space", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (active != null) {
            if (candidate != null) {
                val column = if (rtl) prefs.columns - candidate.column - candidate.columns else candidate.column
                val width = with(density) { (canvasBounds.width / prefs.columns * candidate.columns).toDp() }
                val height = with(density) { (canvasBounds.height / prefs.rows * candidate.rows).toDp() }
                Surface(Modifier.absoluteOffset { IntOffset(
                    (canvasBounds.left - pickerBounds.left + canvasBounds.width / prefs.columns * column).roundToInt(),
                    (canvasBounds.top - pickerBounds.top + canvasBounds.height / prefs.rows * candidate.row).roundToInt()) }
                    .size(width, height), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .75f), shape = MaterialTheme.shapes.medium,
                    border = androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary)) {
                    WidgetPreview(active, false, Modifier.fillMaxSize().padding(8.dp))
                }
            }
            Surface(Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = MaterialTheme.shapes.medium) {
                Text(if (candidate != null) "Release to add widget" else "Drag onto free desktop space",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun WidgetPreview(provider: AppWidgetProviderInfo, iconOnly: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val densityDpi = LocalConfiguration.current.densityDpi
    val bitmap by produceState<ImageBitmap?>(null, provider, iconOnly, densityDpi) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = if (iconOnly) provider.loadIcon(context, 0)
                    else provider.loadPreviewImage(context, 0) ?: provider.loadIcon(context, 0)
                drawable?.let {
                    val w = it.intrinsicWidth.takeIf { dimension -> dimension > 0 } ?: 96
                    val h = it.intrinsicHeight.takeIf { dimension -> dimension > 0 } ?: 96
                    val scale = minOf(1f, 600f / maxOf(w, h))
                    val width = (w * scale).roundToInt().coerceAtLeast(1)
                    val height = (h * scale).roundToInt().coerceAtLeast(1)
                    it.toBitmap(width, height).asImageBitmap()
                }
            }.getOrNull()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            ?: Icon(Icons.Rounded.Widgets, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
    }
}
