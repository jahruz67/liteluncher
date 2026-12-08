package dev.liteluncher.data

internal val LauncherState.minimumDesktopPages: Int get() {
    var lastPage = 0
    fun include(page: Int) {
        if (page in 0..15) lastPage = maxOf(lastPage, page)
    }
    desktopApps.forEach { (page, apps) -> if (apps.isNotEmpty()) include(page) }
    widgets.forEach { include(it.page) }
    pendingWidgets.forEach { include(it.page) }
    shortcuts.forEach { it.container.desktopPage()?.let(::include) }
    return lastPage + 1
}

private fun String.desktopPage(): Int? =
    if (startsWith("desktop:")) substringAfter(':').toIntOrNull() else null

internal fun LauncherState.desktopObstacles(exceptRestoreKey: String = ""): List<WidgetItem> =
    (0 until prefs.desktop.pageCount).flatMap { page ->
        workspacePositions("desktop:$page", prefs.desktop.columns, prefs.desktop.rows).mapIndexed { index, p ->
            WidgetItem(-1 - page * MAX_LAYOUT_APPS - index, p.column, p.row, p.columns, p.rows, page)
        }
    } + pendingWidgets.filter { it.key != exceptRestoreKey }.mapIndexed { index, p -> p.location().copy(id = -100_000 - index) }

private fun LauncherState.workspaceEntries(container: String, folder: FolderItem?): List<String> =
    when {
        container == "home" -> homeApps + homeFolders.map { "folder:$it" }
        container == "dock" -> dockApps + dockFolders.map { "folder:$it" }
        container.startsWith("desktop:") -> container.desktopPage()?.let { desktopApps[it] }.orEmpty()
        folder != null -> folder.apps
        else -> emptyList()
    }

internal fun LauncherState.workspaceKeys(container: String): List<String> {
    val folder = if (container.startsWith("folder:")) folders.find { it.id == container.substringAfter(':') } else null
    val entries = workspaceEntries(container, folder).toCollection(linkedSetOf())
    shortcuts.forEach { if (it.container == container) entries.add(it.layoutKey) }
    if (entries.isEmpty()) return emptyList()
    val order = if (folder != null) folder.entryOrder else positions.asSequence()
        .filter { it.container == container && it.key in entries }
        .sortedWith(compareBy<ItemPosition> { it.row }.thenBy { it.column }).map { it.key }.toList()
    return buildList(entries.size) {
        order.forEach { if (entries.remove(it)) add(it) }
        addAll(entries)
    }
}

/** Keep holes and missing apps in place; new entries use the first unoccupied cell. */
internal fun LauncherState.workspacePositions(container: String, columns: Int, rows: Int): List<ItemPosition> {
    val keys = workspaceKeys(container)
    if (keys.isEmpty()) return emptyList()
    val remaining = keys.toCollection(linkedSetOf())
    val occupied = BooleanArray(columns * rows)
    val result = mutableListOf<ItemPosition>()
    fun reserve(position: ItemPosition): Boolean {
        if (position.column < 0 || position.row < 0 || position.columns < 1 || position.rows < 1 ||
            position.column > columns - position.columns || position.row > rows - position.rows) return false
        for (y in position.row until position.row + position.rows) for (x in position.column until position.column + position.columns) {
            if (occupied[y * columns + x]) return false
        }
        for (y in position.row until position.row + position.rows) for (x in position.column until position.column + position.columns) occupied[y * columns + x] = true
        result.add(position)
        return true
    }
    for (position in positions) {
        if (position.container == container && position.key in remaining && reserve(position)) remaining.remove(position.key)
    }
    var slot = 0
    for (key in remaining) {
        while (slot < occupied.size && occupied[slot]) slot++
        if (slot == occupied.size) break
        reserve(ItemPosition(key, container, slot % columns, slot / columns))
        slot++
    }
    return result
}

internal fun LauncherState.sanitizePositions(): LauncherState {
    val containers = setOf("home", "dock") + (0 until 16).map { "desktop:$it" } + folders.map { "folder:${it.id}" }
    val foldersByContainer = folders.associateBy { "folder:${it.id}" }
    val normalizedShortcuts = shortcuts.map {
        if (it.container in containers || it.container == "library") it else it.copy(container = "home")
    }.distinctBy { it.layoutKey to it.container }
    val shortcutsByContainer = normalizedShortcuts.groupBy({ it.container }, { it.layoutKey })
    val candidates = containers.associateWith { container ->
        (workspaceEntries(container, foldersByContainer[container]) + shortcutsByContainer[container].orEmpty()).toSet()
    }
    val positions = this.positions.asSequence().filter { position ->
        val columns = if (position.container == "dock") 1 else 16
        val rows = if (position.container == "dock") MAX_LAYOUT_APPS else 32
        position.key in candidates[position.container].orEmpty() && position.column >= 0 && position.row >= 0 &&
            position.columns in 1..columns && position.rows in 1..rows &&
            position.column <= columns - position.columns && position.row <= rows - position.rows
    }.distinctBy { it.container to it.key }.groupBy { it.container }.values.flatMap { it.take(MAX_LAYOUT_APPS) }
    val widgets = pendingWidgets.asSequence().mapNotNull { widget ->
        if (widget.key.isBlank() || widget.key.length > 512 || widget.provider.length > 512 ||
            widget.page !in 0..15 || widget.column < 0 || widget.row < 0 ||
            widget.columns !in 1..16 || widget.rows !in 1..32 ||
            widget.column > 16 - widget.columns || widget.row > 32 - widget.rows) return@mapNotNull null
        val provider = android.content.ComponentName.unflattenFromString(widget.provider) ?: return@mapNotNull null
        widget.copy(provider = provider.flattenToString())
    }.distinctBy { it.key }.toList()
    return copy(positions = positions, pendingWidgets = widgets,
        shortcuts = normalizedShortcuts,
        lynxSettings = lynxSettings.entries.asSequence().filter { it.key.length <= 128 && it.value.length <= 2_048 }
            .take(512).associate { it.toPair() })
}
