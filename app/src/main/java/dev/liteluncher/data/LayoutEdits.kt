package dev.liteluncher.data

import dev.liteluncher.platform.WidgetGrid
import java.util.UUID

internal const val MAX_LAYOUT_FOLDERS = 128
internal const val MAX_LAYOUT_APPS = 2_048

enum class LayoutArea(val title: String) { HOME("Home"), DOCK("Dock"), FAVORITES("Favorites") }

internal sealed interface AppDropTarget {
    data class Area(val area: LayoutArea, val atKey: String? = null, val insertBefore: Boolean = false) : AppDropTarget
    data class CreateFolder(val area: LayoutArea, val atKey: String) : AppDropTarget
    data class Folder(val id: String, val atKey: String? = null, val area: LayoutArea? = null, val desktopPage: Int? = null) : AppDropTarget
    data class DesktopCell(val page: Int, val column: Int, val row: Int) : AppDropTarget
    data object Remove : AppDropTarget
}

internal data class LayoutEditResult(val state: LauncherState, val error: String? = null)

internal fun LauncherState.layoutApps(area: LayoutArea): List<String> = when (area) {
    LayoutArea.HOME -> homeApps
    LayoutArea.DOCK -> dockApps
    LayoutArea.FAVORITES -> favoriteApps
}

internal fun LauncherState.layoutLocked(area: LayoutArea): Boolean = when (area) {
    LayoutArea.HOME -> prefs.home.preventChanges
    LayoutArea.DOCK -> prefs.dock.preventChanges
    LayoutArea.FAVORITES -> false
}

internal fun LauncherState.layoutSpace(area: LayoutArea): Int = when (area) {
    LayoutArea.HOME -> {
        val slots = workspacePositions("home", prefs.home.columns, prefs.home.rows)
        if (slots.size < workspaceKeys("home").size) 0
        else prefs.home.rows * prefs.home.columns - slots.sumOf { it.columns * it.rows }
    }
    LayoutArea.DOCK -> MAX_LAYOUT_APPS - dockApps.size - dockFolders.size - shortcuts.count { it.container == "dock" }
    LayoutArea.FAVORITES -> prefs.favorites.maxItems - favoriteApps.size
}.coerceAtLeast(0)

internal fun LauncherState.folderLocked(id: String): Boolean =
    (id in homeFolders && prefs.home.preventChanges) || (id in dockFolders && prefs.dock.preventChanges) ||
        (desktopApps.values.any { "folder:$id" in it } && prefs.desktop.preventChanges)

internal fun LauncherState.withLayoutApps(area: LayoutArea, keys: List<String>): LauncherState {
    val before = layoutApps(area)
    val next = when (area) {
        LayoutArea.HOME -> copy(homeApps = keys)
        LayoutArea.DOCK -> copy(dockApps = keys)
        LayoutArea.FAVORITES -> copy(favoriteApps = keys)
    }
    if (area == LayoutArea.FAVORITES || before == keys || before.toSet() != keys.toSet()) return next
    return next.reorderPositions(if (area == LayoutArea.HOME) "home" else "dock", before, keys)
}

private fun LauncherState.reorderPositions(container: String, before: List<String>, after: List<String>): LauncherState {
    if (before == after) return this
    val keys = before.toSet()
    if (keys != after.toSet()) return this
    val slots = workspacePositions(container,
        if (container == "home") prefs.home.columns else 1,
        if (container == "home") prefs.home.rows else MAX_LAYOUT_APPS)
        .filter { it.key in keys }
        .sortedWith(compareBy<ItemPosition> { it.row }.thenBy { it.column })
    if (slots.size != before.size) return this
    val replacements = after.zip(slots) { key, slot -> slot.copy(key = key) }
    return copy(positions = positions.filterNot { it.container == container && it.key in keys } + replacements)
}

internal fun removeLayoutApp(state: LauncherState, area: LayoutArea, key: String): LauncherState {
    if (state.layoutLocked(area)) return state
    val container = if (area == LayoutArea.HOME) "home" else "dock"
    val positioned = if (area == LayoutArea.FAVORITES) state else state.copy(positions =
        state.positions.filterNot { it.container == container } + state.workspacePositions(container,
            if (area == LayoutArea.HOME) state.prefs.home.columns else 1,
            if (area == LayoutArea.HOME) state.prefs.home.rows else MAX_LAYOUT_APPS).filterNot { it.key == key })
    val next = positioned.withLayoutApps(area, positioned.layoutApps(area) - key)
    return if (area == LayoutArea.FAVORITES) next.copy(prefs = next.prefs.copy(
        favorites = next.prefs.favorites.copy(excluded = next.prefs.favorites.excluded + key)
    )) else next
}

internal fun restoreLayoutApp(state: LauncherState, area: LayoutArea, key: String, index: Int, position: ItemPosition? = null): LayoutEditResult {
    if (state.layoutLocked(area)) return LayoutEditResult(state, "${area.title} is locked")
    if (index < 0) return LayoutEditResult(if (area == LayoutArea.FAVORITES) state.copy(prefs = state.prefs.copy(
        favorites = state.prefs.favorites.copy(excluded = state.prefs.favorites.excluded - key)
    )) else state)
    if (key in state.layoutApps(area)) return LayoutEditResult(state)
    val placed = applyAppDrop(state, key, null, AppDropTarget.Area(area))
    if (placed.error != null) return placed
    if (position != null) {
        val columns = if (area == LayoutArea.HOME) state.prefs.home.columns else 1
        val rows = if (area == LayoutArea.HOME) state.prefs.home.rows else MAX_LAYOUT_APPS
        val others = state.workspacePositions(position.container, columns, rows)
        if (position.column + position.columns > columns || position.row + position.rows > rows || others.any {
            position.column < it.column + it.columns && position.column + position.columns > it.column &&
                position.row < it.row + it.rows && position.row + position.rows > it.row
        }) return LayoutEditResult(state, "The original cell is occupied or outside the grid")
        return LayoutEditResult(placed.state.copy(positions = placed.state.positions.filterNot { it.container == position.container && it.key == key } + position))
    }
    val list = placed.state.layoutApps(area)
    return LayoutEditResult(placed.state.withLayoutApps(area, list.moveLayoutItem(list.lastIndex, index.coerceIn(0, list.lastIndex))))
}

internal fun <T> List<T>.moveLayoutItem(from: Int, to: Int): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

internal fun moveLayoutApp(state: LauncherState, area: LayoutArea, key: String, step: Int): LauncherState {
    if (state.layoutLocked(area)) return state
    val list = state.layoutApps(area)
    val index = list.indexOf(key)
    return state.withLayoutApps(area, list.moveLayoutItem(index, index + step))
}

internal fun moveWorkspaceEntry(state: LauncherState, area: LayoutArea, key: String, step: Int): LauncherState {
    if (state.layoutLocked(area)) return state
    if (area == LayoutArea.FAVORITES) return moveLayoutApp(state, area, key, step)
    val container = if (area == LayoutArea.HOME) "home" else "dock"
    val columns = if (area == LayoutArea.HOME) state.prefs.home.columns else 1
    val rows = if (area == LayoutArea.HOME) state.prefs.home.rows else MAX_LAYOUT_APPS
    val slots = state.workspacePositions(container, columns, rows)
        .sortedWith(compareBy<ItemPosition> { it.row }.thenBy { it.column })
    val index = slots.indexOfFirst { it.key == key }
    val destination = index + step
    if (index < 0 || destination !in slots.indices || destination == index) return state
    val positions = slots.toMutableList()
    positions[index] = slots[index].copy(key = slots[destination].key)
    positions[destination] = slots[destination].copy(key = key)
    val placed = slots.mapTo(hashSetOf()) { it.key }
    return state.copy(positions = state.positions.filterNot { it.container == container && it.key in placed } + positions)
}

internal fun applyAppDrop(state: LauncherState, key: String, source: LayoutArea?, target: AppDropTarget, sourceFolder: String? = null): LayoutEditResult {
    if (source != null && state.layoutLocked(source)) return LayoutEditResult(state, "${source.title} is locked")
    if (sourceFolder != null && (state.folders.none { it.id == sourceFolder } || state.folderLocked(sourceFolder)))
        return LayoutEditResult(state, "The source folder is unavailable or locked")
    val result = when (target) {
        AppDropTarget.Remove -> when {
            sourceFolder != null -> {
                val nextFolders = state.folders.map {
                    if (it.id == sourceFolder) it.copy(apps = it.apps - key, entryOrder = it.entryOrder - key) else it
                }
                LayoutEditResult(state.copy(folders = nextFolders))
            }
            source != null -> LayoutEditResult(removeLayoutApp(state, source, key))
            else -> LayoutEditResult(state, "This app is not a pinned entry")
        }
        is AppDropTarget.Area -> placeLayoutApp(state, key, source, target)
        is AppDropTarget.CreateFolder -> createLayoutFolder(state, key, source, target)
        is AppDropTarget.Folder -> placeFolderApp(state, key, source, target)
        is AppDropTarget.DesktopCell -> placeDesktopApp(state, key, source, target)
    }
    val staysInFolder = target is AppDropTarget.Folder && target.id == sourceFolder ||
        target is AppDropTarget.Area && target.area == LayoutArea.FAVORITES
    if (result.error != null || result.state == state) return result
    if (sourceFolder == null || staysInFolder) return result.copy(state = result.state.collapseSmallFolders())
    return result.copy(state = result.state.copy(folders = result.state.folders.map {
        if (it.id == sourceFolder) it.copy(apps = it.apps - key, entryOrder = it.entryOrder - key) else it
    }).collapseSmallFolders())
}

private fun placeDesktopApp(state: LauncherState, key: String, source: LayoutArea?, target: AppDropTarget.DesktopCell,
    findFreeCell: Boolean = false): LayoutEditResult {
    if (state.prefs.desktop.preventChanges) return LayoutEditResult(state, "Desktop is locked")
    if (target.page !in 0 until state.prefs.desktop.pageCount) return LayoutEditResult(state, "This desktop page is unavailable")
    val container = "desktop:${target.page}"
    val columns = state.prefs.desktop.columns
    val rows = state.prefs.desktop.rows
    val entries = state.workspacePositions(container, columns, rows)
    val previous = entries.indexOfFirst { it.key == key }
    val span = entries.getOrNull(previous)
    val candidate = WidgetItem(0, target.column, target.row, span?.columns ?: 1, span?.rows ?: 1, target.page)
    val appCells = entries.mapIndexed { index, p -> WidgetItem(-index - 1, p.column, p.row, p.columns, p.rows, target.page) }
    val pending = state.pendingWidgets.filter { it.page == target.page }.mapIndexed { index, p ->
        p.location().copy(id = -100_000 - index)
    }
    val visibleWidgets = WidgetGrid.arrange(state.widgets.filter { it.page == target.page }, columns, rows, appCells + pending).placed
    val occupied = appCells.filterIndexed { index, _ -> index != previous } + pending + visibleWidgets
    val placed = if (findFreeCell) WidgetGrid.place(candidate, occupied, columns, rows)
        else candidate.takeIf { WidgetGrid.fits(it, occupied, columns, rows) }
    if (placed == null) return LayoutEditResult(state, if (findFreeCell) "There is no free desktop cell for this folder" else "This desktop cell is occupied")
    var next = state.copy(desktopApps = state.desktopApps + (target.page to (state.desktopApps[target.page].orEmpty() + key).distinct()),
        positions = state.positions.filterNot { it.container == container && it.key == key } +
            ItemPosition(key, container, placed.column, placed.row, placed.columns, placed.rows))
    if (source != null && source != LayoutArea.FAVORITES) next = next.withLayoutApps(source, next.layoutApps(source) - key)
    return LayoutEditResult(next)
}

// Count shortcuts as folder members when normalizing restored layouts and edits.
internal fun LauncherState.collapseSmallFolders(): LauncherState {
    if (folders.isEmpty()) return this
    val folderShortcuts = shortcuts.filter { it.container.startsWith("folder:") }.groupBy { it.container }
    val small = folders.filter { folder -> folder.apps.size + folderShortcuts["folder:${folder.id}"].orEmpty().size == 1 }
    if (small.isEmpty()) return this
    val ids = small.map { it.id }.toSet()
    val byContainer = small.associateBy { "folder:${it.id}" }
    val replacements = byContainer.mapValues { (container, folder) ->
        folder.apps.firstOrNull() ?: folderShortcuts.getValue(container).single().layoutKey
    }
    return copy(
        homeApps = (homeApps + small.filter { it.id in homeFolders }.flatMap { it.apps }).distinct(),
        dockApps = (dockApps + small.filter { it.id in dockFolders }.flatMap { it.apps }).distinct(),
        homeFolders = homeFolders - ids, dockFolders = dockFolders - ids,
        folders = folders.filterNot { it.id in ids },
        shortcuts = shortcuts.flatMap { shortcut ->
            val folder = byContainer[shortcut.container]
            if (folder == null) listOf(shortcut) else {
                val targets = mutableListOf<String>()
                if (folder.id in dockFolders) targets.add("dock")
                if (folder.id in homeFolders) targets.add("home")
                desktopApps.forEach { (page, keys) ->
                    if ("folder:${folder.id}" in keys) targets.add("desktop:$page")
                }
                if (targets.isEmpty()) targets.add("home")
                targets.distinct().map { shortcut.copy(container = it) }
            }
        },
        positions = positions.mapNotNull { position ->
            if (position.key !in replacements) position else replacements[position.key]?.let { position.copy(key = it) }
        },
        desktopApps = desktopApps.mapValues { (_, keys) ->
            keys.mapNotNull { key ->
                val folder = byContainer[key]
                if (folder == null) key else folder.apps.firstOrNull()
            }.distinct()
        }
    )
}

internal fun applyFolderDrop(state: LauncherState, id: String, source: LayoutArea?, target: AppDropTarget,
    sourcePage: Int? = null): LayoutEditResult {
    if (state.folders.none { it.id == id }) return LayoutEditResult(state, "This folder no longer exists")
    if (state.folderLocked(id)) return LayoutEditResult(state, "This folder is locked")
    if ((source == LayoutArea.HOME && id !in state.homeFolders) || (source == LayoutArea.DOCK && id !in state.dockFolders) ||
        (sourcePage != null && "folder:$id" !in state.desktopApps[sourcePage].orEmpty())) {
        return LayoutEditResult(state, "This folder is no longer on the source screen")
    }
    if (target is AppDropTarget.Folder && target.id == id) return LayoutEditResult(state)
    fun LauncherState.withoutSource(targetArea: LayoutArea? = null, targetPage: Int? = null): LauncherState {
        val sourceContainer = when {
            source == LayoutArea.HOME && targetArea != source -> "home"
            source == LayoutArea.DOCK && targetArea != source -> "dock"
            sourcePage != null && targetPage != sourcePage -> "desktop:$sourcePage"
            else -> return this
        }
        return copy(
            homeFolders = if (sourceContainer == "home") homeFolders - id else homeFolders,
            dockFolders = if (sourceContainer == "dock") dockFolders - id else dockFolders,
            desktopApps = if (sourcePage != null && targetPage != sourcePage) desktopApps +
                (sourcePage to (desktopApps[sourcePage].orEmpty() - "folder:$id")) else desktopApps,
            positions = positions.filterNot { it.container == sourceContainer && it.key == "folder:$id" }
        )
    }
    if (target == AppDropTarget.Remove) return LayoutEditResult(state.copy(
        folders = state.folders.filterNot { it.id == id }, homeFolders = state.homeFolders - id,
        dockFolders = state.dockFolders - id,
        desktopApps = state.desktopApps.mapValues { it.value - "folder:$id" },
        shortcuts = state.shortcuts.map { if (it.container == "folder:$id") it.copy(container = "library") else it },
        positions = state.positions.filterNot { it.key == "folder:$id" || it.container == "folder:$id" }
    ))
    if (target is AppDropTarget.DesktopCell) {
        val result = placeDesktopApp(state, "folder:$id", null, target)
        return if (result.error != null) result else result.copy(state = result.state.withoutSource(targetPage = target.page))
    }
    val targetPage = (target as? AppDropTarget.Folder)?.desktopPage
    if (targetPage != null) {
        val result = placeDesktopApp(state, "folder:$id", null, AppDropTarget.DesktopCell(targetPage, 0, 0), findFreeCell = true)
        return if (result.error != null) result else result.copy(state = result.state.withoutSource(targetPage = targetPage))
    }
    val area = when (target) {
        is AppDropTarget.Area -> target.area
        is AppDropTarget.Folder -> target.area ?: return LayoutEditResult(state)
        else -> return LayoutEditResult(state)
    }
    if (area == LayoutArea.FAVORITES) return LayoutEditResult(state)
    if (state.layoutLocked(area)) return LayoutEditResult(state, "${area.title} is locked")
    val before = if (area == LayoutArea.HOME) state.homeFolders else state.dockFolders
    if (id !in before && state.layoutSpace(area) == 0) return LayoutEditResult(state, "${area.title} is full")
    val list = before - id
    val at = (target as? AppDropTarget.Folder)?.id?.let { list.indexOf(it) } ?: -1
    val ordered = list.toMutableList().apply { add(if (at >= 0) at else size, id) }
    val next = state.copy(
        homeFolders = if (area == LayoutArea.HOME) ordered else state.homeFolders,
        dockFolders = if (area == LayoutArea.DOCK) ordered else state.dockFolders
    ).withoutSource(targetArea = area)
    val container = if (area == LayoutArea.HOME) "home" else "dock"
    val anchor = (target as? AppDropTarget.Area)?.atKey ?: (target as? AppDropTarget.Folder)?.let { "folder:${it.id}" }
    if (area == LayoutArea.DOCK && target is AppDropTarget.Area && target.insertBefore) {
        return LayoutEditResult(next.insertDockEntry(state, "folder:$id", anchor))
    }
    return LayoutEditResult(if (anchor != null) next.positionBefore(state, container, "folder:$id", anchor)
        else next.reorderPositions(container, before.map { "folder:$it" }, ordered.map { "folder:$it" }))
}

private fun createLayoutFolder(state: LauncherState, key: String, source: LayoutArea?, target: AppDropTarget.CreateFolder): LayoutEditResult {
    val area = target.area
    if (area == LayoutArea.FAVORITES) return LayoutEditResult(state, "Folders can only be created on Home or Dock")
    if (state.layoutLocked(area)) return LayoutEditResult(state, "${area.title} is locked")
    if (key == target.atKey) return LayoutEditResult(state)
    val apps = state.layoutApps(area)
    if (target.atKey !in apps) return LayoutEditResult(state, "This app is no longer on ${area.title}")
    if (state.folders.size >= MAX_LAYOUT_FOLDERS) return LayoutEditResult(state, "The folder limit has been reached")
    val folder = FolderItem(UUID.randomUUID().toString(), "Folder", listOf(target.atKey, key))
    var next = state.withLayoutApps(area, apps - folder.apps.toSet()).copy(folders = state.folders + folder)
    next = if (area == LayoutArea.HOME) next.copy(homeFolders = next.homeFolders + folder.id)
        else next.copy(dockFolders = next.dockFolders + folder.id)
    if (source != null && source != area && source != LayoutArea.FAVORITES)
        next = next.withLayoutApps(source, next.layoutApps(source) - key)
    val container = if (area == LayoutArea.HOME) "home" else "dock"
    val anchor = state.workspacePositions(container, if (area == LayoutArea.HOME) state.prefs.home.columns else 1,
        if (area == LayoutArea.HOME) state.prefs.home.rows else MAX_LAYOUT_APPS).find { it.key == target.atKey }
    return LayoutEditResult(if (anchor == null) next else next.copy(positions = next.positions.filterNot {
        it.container == container && it.key in folder.apps
    } + anchor.copy(key = "folder:${folder.id}")))
}

private fun placeLayoutApp(state: LauncherState, key: String, source: LayoutArea?, target: AppDropTarget.Area): LayoutEditResult {
    val area = target.area
    if (state.layoutLocked(area)) return LayoutEditResult(state, "${area.title} is locked")
    val list = state.layoutApps(area)
    if (key !in list && state.layoutSpace(area) == 0) return LayoutEditResult(state, "${area.title} is full. Remove an entry or increase its size in Settings.")
    val from = list.indexOf(key)
    val to = target.atKey?.let { list.indexOf(it) } ?: -1
    val ordered = if (from >= 0 && to >= 0) list.moveLayoutItem(from, to)
        else (list - key).toMutableList().apply { add(if (to >= 0) to.coerceAtMost(size) else size, key) }
    var next = state.withLayoutApps(area, ordered)
    if (area == LayoutArea.DOCK && target.insertBefore) {
        next = next.insertDockEntry(state, key, target.atKey)
    } else if (area != LayoutArea.FAVORITES && target.atKey != null && key !in list) {
        next = next.positionBefore(state, if (area == LayoutArea.HOME) "home" else "dock", key, target.atKey)
    }
    if (source != null && source != area && source != LayoutArea.FAVORITES && area != LayoutArea.FAVORITES) {
        next = next.withLayoutApps(source, next.layoutApps(source) - key)
    }
    if (area == LayoutArea.FAVORITES) next = next.copy(prefs = next.prefs.copy(
        favorites = next.prefs.favorites.copy(excluded = next.prefs.favorites.excluded - key)
    ))
    return LayoutEditResult(next)
}

private fun LauncherState.insertDockEntry(before: LauncherState, key: String, anchor: String?): LauncherState {
    val positioned = if (anchor == key) copy(positions = positions.filterNot { it.container == "dock" } +
        before.positions.filter { it.container == "dock" }) else positionBefore(before, "dock", key, anchor)
    val order = positioned.workspacePositions("dock", 1, MAX_LAYOUT_APPS).sortedBy { it.row }.map { it.key }
    return positioned.copy(dockApps = order.filter { it in dockApps },
        dockFolders = order.mapNotNull { it.takeIf { it.startsWith("folder:") }?.substringAfter(':') }.filter { it in dockFolders })
}

private fun LauncherState.positionBefore(before: LauncherState, container: String, key: String, anchor: String?): LauncherState {
    val columns = if (container == "home") prefs.home.columns else 1
    val rows = if (container == "home") prefs.home.rows else MAX_LAYOUT_APPS
    val old = before.workspacePositions(container, columns, rows)
    val order = (if (container == "dock") old.sortedBy { it.row }.map { it.key } else before.workspaceKeys(container)).toMutableList().apply {
        remove(key)
        val index = anchor?.let(::indexOf) ?: -1
        add(if (index < 0) size else index, key)
    }
    val oldCells = old.mapTo(hashSetOf()) { it.column to it.row }
    val cells = (old + workspacePositions(container, columns, rows).filter { (it.column to it.row) !in oldCells })
        .sortedWith(compareBy<ItemPosition> { it.row }.thenBy { it.column })
    return copy(positions = positions.filterNot { it.container == container } + order.zip(cells) { item, cell -> cell.copy(key = item) })
}

private fun placeFolderApp(state: LauncherState, key: String, source: LayoutArea?, target: AppDropTarget.Folder): LayoutEditResult {
    val id = target.id
    val folder = state.folders.find { it.id == id } ?: return LayoutEditResult(state, "This folder no longer exists")
    if (state.folderLocked(id)) return LayoutEditResult(state, "This folder is on a locked layout")
    if (key !in folder.apps && folder.apps.size >= MAX_LAYOUT_APPS) return LayoutEditResult(state, "This folder is full")
    val currentOrder = state.workspaceKeys("folder:$id")
    val from = currentOrder.indexOf(key)
    val to = target.atKey?.let(currentOrder::indexOf) ?: -1
    val entryOrder = when {
        from >= 0 && to >= 0 -> currentOrder.moveLayoutItem(from, to)
        from >= 0 -> currentOrder
        else -> currentOrder.toMutableList().apply { add(if (to >= 0) to else size, key) }
    }
    val appKeys = (folder.apps + key).toHashSet()
    val ordered = entryOrder.filter { it in appKeys }
    var next = state.copy(folders = state.folders.map { if (it.id == id) it.copy(apps = ordered, entryOrder = entryOrder) else it })
    if (source != null && source != LayoutArea.FAVORITES) next = next.withLayoutApps(source, next.layoutApps(source) - key)
    return LayoutEditResult(next)
}

internal fun toggleLayoutFolder(state: LauncherState, area: LayoutArea, id: String): LauncherState {
    if (area == LayoutArea.FAVORITES || state.layoutLocked(area) || state.folders.none { it.id == id }) return state
    val list = if (area == LayoutArea.HOME) state.homeFolders else state.dockFolders
    if (id !in list && state.layoutSpace(area) == 0) return state
    val next = if (id in list) list - id else list + id
    return if (area == LayoutArea.HOME) state.copy(homeFolders = next) else state.copy(dockFolders = next)
}

internal fun moveLayoutFolder(state: LauncherState, area: LayoutArea, id: String, step: Int): LauncherState {
    if (area == LayoutArea.FAVORITES || state.layoutLocked(area)) return state
    val list = if (area == LayoutArea.HOME) state.homeFolders else state.dockFolders
    val index = list.indexOf(id)
    val next = list.moveLayoutItem(index, index + step)
    val changed = if (area == LayoutArea.HOME) state.copy(homeFolders = next) else state.copy(dockFolders = next)
    return changed.reorderPositions(if (area == LayoutArea.HOME) "home" else "dock", list.map { "folder:$it" }, next.map { "folder:$it" })
}
