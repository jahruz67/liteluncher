package dev.liteluncher.data

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Xml
import android.util.Base64
import dev.liteluncher.platform.decodeIconUri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.xmlpull.v1.XmlPullParser
import kotlin.math.roundToInt

/** Converts a portable JSON backup or a Lynx XML archive before any saved state is changed. */
internal object LauncherBackup {
    private const val MAX_BYTES = 1_048_576
    private const val MAX_ICON_BYTES = 196_608
    private val json = Json { encodeDefaults = true }
    private val imageFileName = Regex("[A-Za-z0-9_-]+\\.png")
    private val xmlRoots = mapOf(
        "settings.xml" to "settings", "desktop.xml" to "desktops", "dock.xml" to "dock",
        "folders.xml" to "folders", "favorite_applications.xml" to "favorite_applications",
        "hidden_applications.xml" to "hidden_apps", "custom_applications.xml" to "custom_apps",
        "shortcuts.xml" to "shortcuts", "searchHistory.xml" to "search_history"
    )

    fun read(stream: InputStream): String {
        val bytes = readLimited(stream)
        val zipSignature = bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte() &&
            ((bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) || (bytes[2] == 5.toByte() && bytes[3] == 6.toByte()))
        if (!zipSignature) {
            return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        }
        val (documents, images) = readArchive(bytes)
        require(listOf("settings.xml", "desktop.xml", "dock.xml").all { it in documents }) {
            "This ZIP is not a supported Lynx launcher backup"
        }
        return json.encodeToString(convert(documents, images))
    }

    /** Embed picked icon images so exports do not depend on another device's URI grants. */
    fun portableIcons(context: Context, json: String, onMissingIcons: (Int) -> Unit = {}): String {
        val state = this.json.decodeFromString(LauncherState.serializer(), json)
        val base = state.copy(
            overrides = state.overrides.mapValues { (_, override) -> override.copy(iconUri = "") },
            folders = state.folders.map { it.copy(iconUri = "") }
        )
        var remaining = MAX_BYTES - this.json.encodeToString(base).toByteArray(Charsets.UTF_8).size
        require(remaining >= 0) { "Backup exceeds the 1 MiB limit before adding custom icons" }
        var missing = 0
        val includedIcons = mutableMapOf<String, BackupIcon>()
        fun size(icon: BackupIcon?) = if (icon == null) 4 else this.json.encodeToString(icon).toByteArray(Charsets.UTF_8).size
        fun icon(uri: String, fallback: BackupIcon?): BackupIcon? {
            val picked = includedIcons[uri] ?: runCatching { readIcon(context, uri) }.getOrNull()
            if (picked != null) {
                val change = size(picked) - size(fallback)
                if (change <= remaining) {
                    remaining -= change
                    includedIcons[uri] = picked
                    return picked
                }
            }
            if (fallback == null) missing++
            return fallback
        }
        val overrides = state.overrides.mapValues { (_, override) ->
            if (override.iconUri.isBlank()) override else override.copy(iconUri = "", backupIcon = icon(override.iconUri, override.backupIcon))
        }
        val folders = state.folders.map { folder ->
            if (folder.iconUri.isBlank()) folder else folder.copy(iconUri = "", backupIcon = icon(folder.iconUri, folder.backupIcon))
        }
        onMissingIcons(missing)
        return this.json.encodeToString(base.copy(overrides = overrides, folders = folders))
    }

    private fun readIcon(context: Context, value: String): BackupIcon {
        val uri = Uri.parse(value)
        val bitmap = decodeIconUri(context, uri) ?: error("A custom icon could not be read")
        try {
            val output = ByteArrayOutputStream()
            require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "A custom icon could not be saved" }
            if (output.size() > MAX_ICON_BYTES) {
                val scale = 192f / maxOf(bitmap.width, bitmap.height)
                val thumbnail = Bitmap.createScaledBitmap(bitmap,
                    (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                    (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
                try {
                    output.reset()
                    require(thumbnail.compress(Bitmap.CompressFormat.PNG, 100, output)) { "A custom icon could not be saved" }
                } finally {
                    if (thumbnail !== bitmap) thumbnail.recycle()
                }
            }
            require(output.size() <= MAX_ICON_BYTES) { "A custom icon is too large to back up" }
            return BackupIcon(bitmap = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
        } finally { bitmap.recycle() }
    }

    private fun readLimited(stream: InputStream): ByteArray = ByteArrayOutputStream().let { output ->
        copyLimited(stream, MAX_BYTES, output)
        output.toByteArray()
    }

    private fun copyLimited(stream: InputStream, limit: Int, output: ByteArrayOutputStream?): Int {
        val buffer = ByteArray(8192)
        var size = 0
        while (true) {
            var count = stream.read(buffer)
            if (count < 0) break
            if (count == 0) {
                val byte = stream.read()
                if (byte < 0) break
                buffer[0] = byte.toByte()
                count = 1
            }
            require(count <= limit - size) { "Backup exceeds the 1 MiB limit" }
            output?.write(buffer, 0, count)
            size += count
        }
        return size
    }

    private fun readArchive(bytes: ByteArray): Pair<Map<String, Node>, Map<String, String>> {
        val documents = linkedMapOf<String, Node>()
        val images = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var total = 0
            var entries = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= 128) { "Backup contains too many files" }
                val rootName = xmlRoots[entry.name]
                val isImage = imageFileName.matches(entry.name)
                if (rootName == null && !isImage) {
                    total += copyLimited(zip, MAX_BYTES - total, null)
                    continue
                }
                if (isImage) require(entry.name !in images) { "Backup contains duplicate files" }
                else require(entry.name !in documents) { "Backup contains duplicate files" }
                val output = ByteArrayOutputStream()
                total += copyLimited(zip, if (isImage) minOf(MAX_BYTES - total, MAX_ICON_BYTES) else MAX_BYTES - total, output)
                val content = output.toByteArray()
                if (isImage) {
                    images[entry.name] = Base64.encodeToString(content, Base64.NO_WRAP)
                } else {
                    val root = parseXml(content)
                    require(root.name == rootName) { "Invalid Lynx backup file: ${entry.name}" }
                    documents[entry.name] = root
                }
            }
        }
        return documents to images
    }

    private data class Node(val name: String, val attributes: Map<String, String>, val children: MutableList<Node> = mutableListOf()) {
        operator fun get(attribute: String): String = attributes[attribute].orEmpty()
        fun children(name: String): List<Node> = children.filter { it.name == name }
    }

    private fun parseXml(bytes: ByteArray): Node {
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        val stack = mutableListOf<Node>()
        var root: Node? = null
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.DOCDECL -> error("XML document declarations are not supported in backups")
                XmlPullParser.START_TAG -> {
                    require(stack.size < 32) { "Backup is nested too deeply" }
                    val node = Node(parser.name, (0 until parser.attributeCount).associate {
                        parser.getAttributeName(it) to parser.getAttributeValue(it)
                    })
                    if (stack.isEmpty()) {
                        require(root == null) { "Malformed backup XML" }
                        root = node
                    } else stack.last().children.add(node)
                    stack.add(node)
                }
                XmlPullParser.END_TAG -> stack.removeAt(stack.lastIndex)
            }
        }
        require(stack.isEmpty()) { "Malformed backup XML" }
        return requireNotNull(root) { "Backup XML is empty" }
    }

    private fun appKey(node: Node): String? = appKey(node["name"], node["profile"])

    private fun appKey(raw: String, profile: String = ""): String? {
        if (raw.isBlank()) return null
        val name = raw.removePrefix("A:")
        val component = ComponentName.unflattenFromString(name.substringBeforeLast('|', name))
            ?: error("Invalid application in Lynx backup")
        val serial = (if ('|' in name) name.substringAfterLast('|') else profile.ifEmpty { "0" }).toLongOrNull()
        require(serial != null && serial >= 0) { "Invalid application profile in Lynx backup" }
        return "${component.flattenToString()}|$serial"
    }

    private fun List<Node>.apps(): List<String> = filter { it.name == "application" }.mapNotNull(::appKey).distinct()

    private fun Node.ordered(): List<Node> {
        return children.map { node ->
            val position = node["position"]
            val row = position.substringAfter(':', "").substringBefore(':').toIntOrNull() ?: Int.MAX_VALUE
            val column = position.substringBefore(':').toIntOrNull() ?: Int.MAX_VALUE
            Triple(row, column, node)
        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
    }

    private fun Node.icon(images: Map<String, String>): BackupIcon? {
        val bitmap = images["${this["bitmap"]}.png"].orEmpty()
        return BackupIcon(bitmap, this["icon_pack"], this["icon_name"])
            .takeIf { it.bitmap.isNotEmpty() || (it.packageName.isNotEmpty() && it.resourceName.isNotEmpty()) }
    }

    private fun Node.entryKey(shortcuts: Map<String, PinnedShortcut>): String? = when (name) {
        "application" -> appKey(this)
        "folder" -> "folder:lynx-${this["id"]}"
        "shortcut" -> shortcuts[this["id"]]?.layoutKey ?: error("Lynx backup is missing a shortcut")
        else -> null
    }

    private fun Node.position(key: String, container: String, columns: Int, rows: Int): ItemPosition {
        val coordinates = this["position"].split(':').map { it.toIntOrNull() }
        require(coordinates.size == 4 && coordinates.all { it != null }) { "Invalid item position in Lynx backup" }
        val (left, top, right, bottom) = coordinates.map { requireNotNull(it) }
        require(left >= 0 && top >= 0 && right > left && bottom > top && right <= columns && bottom <= rows) {
            "A Lynx item is outside its saved grid"
        }
        return ItemPosition(key, container, left, top, right - left, bottom - top)
    }

    private fun convert(documents: Map<String, Node>, images: Map<String, String>): LauncherState {
        val boards = documents.getValue("desktop.xml").children("board")
        val home = boards.singleOrNull { it["isHome"] == "true" }
        requireNotNull(home) { "Lynx backup must contain one home board" }
        val homeItems = home.ordered()
        val dockItems = documents.getValue("dock.xml").children
        val folderNodes = documents["folders.xml"]?.children("folder").orEmpty()
        val desktopBoards = boards.filter { it !== home }
        val basePrefs = preferences(documents.getValue("settings.xml"), desktopBoards.size.coerceAtLeast(1))
        val homeWidgets = home.children("widget")
        require(desktopBoards.size + (if (homeWidgets.isNotEmpty()) 1 else 0) <= 16) { "Backup contains more than 16 desktop pages" }
        val prefs = if (homeWidgets.isEmpty()) basePrefs else basePrefs.copy(desktop = basePrefs.desktop.copy(
            pageCount = desktopBoards.size + 1, columns = maxOf(basePrefs.desktop.columns, basePrefs.home.columns),
            rows = maxOf(basePrefs.desktop.rows, basePrefs.home.rows)))
        val containers = linkedMapOf("home" to homeItems, "dock" to dockItems)
        desktopBoards.forEachIndexed { index, board -> containers["desktop:$index"] = board.ordered() }
        folderNodes.forEach { containers["folder:lynx-${it["id"]}"] = it.children }
        val shortcutContainers = mutableMapOf<String, MutableSet<String>>()
        containers.forEach { (container, items) ->
            items.forEach { if (it.name == "shortcut") shortcutContainers.getOrPut(it["id"]) { linkedSetOf() }.add(container) }
        }
        val shortcutsById = linkedMapOf<String, PinnedShortcut>()
        for (node in documents["shortcuts.xml"]?.children("deep_shortcut").orEmpty()) {
            val serial = node["user"].ifEmpty { "0" }.toLongOrNull()
            require(serial != null && serial >= 0) { "Invalid shortcut profile in Lynx backup" }
            val id = node["db_id"]
            require(id.isNotBlank() && id !in shortcutsById) { "Missing or duplicate Lynx shortcut ID" }
            shortcutsById[id] = PinnedShortcut(node["id"], node["package"], node["custom_label"].ifBlank { node["label"] },
                serial, "library", node.icon(images))
        }
        val folders = folderNodes.map { folder ->
            require(folder["id"].isNotBlank()) { "Lynx folder is missing its ID" }
            FolderItem("lynx-${folder["id"]}", folder["name"], folder.children.apps(),
                entryOrder = folder.children.mapNotNull { it.entryKey(shortcutsById) }, backupIcon = folder.icon(images))
        }
        require(folders.distinctBy { it.id }.size == folders.size) { "Duplicate Lynx folder ID" }
        val favorites = orderedFavorites(documents["favorite_applications.xml"]?.children("application").orEmpty())
        val launches = documents["favorite_applications.xml"]?.children("application").orEmpty().mapNotNull { node ->
            val key = appKey(node) ?: return@mapNotNull null
            key to (node["score"].toIntOrNull() ?: 0).coerceAtLeast(0)
        }.toMap()
        val positions = containers.filterKeys { !it.startsWith("folder:") }.flatMap { (container, children) ->
            children.mapIndexedNotNull { index, node ->
                val key = node.entryKey(shortcutsById) ?: return@mapIndexedNotNull null
                if (container == "dock") ItemPosition(key, container, 0, index)
                else node.position(key, container, if (container == "home") prefs.home.columns else prefs.desktop.columns,
                    if (container == "home") prefs.home.rows else prefs.desktop.rows)
            }
        }
        val pendingWidgets = (desktopBoards + if (homeWidgets.isEmpty()) emptyList() else listOf(home)).flatMapIndexed { page, board ->
            board.children("widget").map { node ->
                val key = "lynx-widget:$page:${node["id"]}"
                val position = node.position(key, "desktop:$page", prefs.desktop.columns, prefs.desktop.rows)
                require(ComponentName.unflattenFromString(node["provider"]) != null) { "Invalid Lynx widget provider" }
                PortableWidget(key, node["provider"], position.column, position.row, position.columns, position.rows, page)
            }
        }
        return LauncherState(
            prefs = prefs, initialized = true,
            homeApps = homeItems.apps(), dockApps = dockItems.apps(), favoriteApps = favorites,
            homeFolders = homeItems.filter { it.name == "folder" }.map { "lynx-${it["id"]}" },
            dockFolders = dockItems.filter { it.name == "folder" }.map { "lynx-${it["id"]}" },
            folders = folders, shortcuts = shortcutsById.flatMap { (id, shortcut) ->
                val locations = shortcutContainers[id]
                if (locations.isNullOrEmpty()) listOf(shortcut) else locations.map { shortcut.copy(container = it) }
            }, launches = launches, positions = positions,
            pendingWidgets = pendingWidgets,
            lynxSettings = documents.getValue("settings.xml").children.associate { it.name to it["value"] },
            hiddenApps = documents["hidden_applications.xml"]?.children.orEmpty().apps().toSet(),
            desktopApps = desktopBoards.indices.associateWith { index ->
                containers.getValue("desktop:$index").filter { it.name != "shortcut" }.mapNotNull { it.entryKey(shortcutsById) }.distinct()
            },
            overrides = documents["custom_applications.xml"]?.children.orEmpty().mapNotNull { node ->
                val key = appKey(node) ?: return@mapNotNull null
                key to AppOverride(label = node["custom_label"].ifBlank { node["label"] }, backupIcon = node.icon(images))
            }.toMap(),
            history = documents["searchHistory.xml"]?.children("entry").orEmpty()
                .map { it["query"] }.filter { it.isNotBlank() }.distinct()
        )
    }

    private fun orderedFavorites(nodes: List<Node>): List<String> {
        val byName = nodes.associateBy { it["name"] to it["profile"] }
        val successors = nodes.map { it["next"] to it["profile"] }.toSet()
        val visited = mutableSetOf<String>()
        val result = mutableListOf<String>()
        for (start in nodes.filter { (it["name"] to it["profile"]) !in successors } + nodes) {
            var current: Node? = start
            while (current != null) {
                val key = appKey(current) ?: break
                if (!visited.add(key)) break
                result.add(key)
                current = byName[current["next"] to current["profile"]]
            }
        }
        return result
    }

    private fun preferences(settings: Node, pages: Int): LauncherPrefs {
        val values = settings.children.associate { it.name to it["value"] }
        fun boolean(name: String): Boolean? = when (val value = values[name]) {
            "0" -> false
            "1" -> true
            else -> value?.toBooleanStrictOrNull()
        }
        fun flag(name: String, default: Boolean): Boolean = boolean(name) ?: default
        fun number(name: String, default: Int): Int = values[name]?.toIntOrNull() ?: default
        fun scale(name: String, default: Float): Float = values[name]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default
        fun text(name: String, default: String): String = values[name]?.takeIf { it.isNotBlank() } ?: default
        val defaults = LauncherPrefs()
        fun grid(prefix: String, default: GridPrefs) = default.copy(
            columns = number("${prefix}_columns", default.columns), rows = number("${prefix}_rows", default.rows),
            labels = flag("${prefix}_show_text", default.labels), multiline = flag("${prefix}_multiline", default.multiline),
            iconScale = scale("${prefix}_icon_scale", default.iconScale), textScale = scale("${prefix}_text_scale", default.textScale),
            padding = number("${prefix}_padding", default.padding), spacing = number("${prefix}_spacing", default.spacing),
            listMode = flag("${prefix}_list_mode", default.listMode), preventChanges = flag("${prefix}_prevent_changes", default.preventChanges)
        )
        val desktopColumns = number("desktop_columns_portrait", defaults.desktop.columns)
        val desktopRows = number("desktop_rows_portrait", defaults.desktop.rows)
        return defaults.copy(
            home = grid("home", defaults.home), drawer = grid("apps", defaults.drawer),
            clock = defaults.clock.copy(clockApp = appKey(values["home_clock_app"].orEmpty()) ?: defaults.clock.clockApp,
                enabled = flag("home_show_time", defaults.clock.enabled), analog = flag("home_analog_clock", defaults.clock.analog),
                use24Hour = flag("home_24_hour", defaults.clock.use24Hour), showDate = flag("home_show_date", defaults.clock.showDate),
                showDay = flag("home_show_day", defaults.clock.showDay), showYear = flag("home_show_year", defaults.clock.showYear),
                size = number("home_clock_size", defaults.clock.size), color = text("home_clock_color", defaults.clock.color)),
            dock = defaults.dock.copy(allApps = flag("dock_show_all_apps", defaults.dock.allApps),
                enabled = flag("dock_show", defaults.dock.enabled), side = text("dock_position", defaults.dock.side),
                autoHide = flag("dock_auto_hide", defaults.dock.autoHide), hideOnScroll = flag("dock_hide_on_scroll", defaults.dock.hideOnScroll),
                showWhenScrolling = flag("dock_show_when_scrolling", defaults.dock.showWhenScrolling),
                maxItems = number("dock_max_items", defaults.dock.maxItems), folderStack = flag("dock_folder_stack", defaults.dock.folderStack),
                labels = flag("dock_show_text", defaults.dock.labels), iconScale = scale("dock_icon_scale", defaults.dock.iconScale)),
            desktop = defaults.desktop.copy(columns = desktopColumns, rows = desktopRows, pageCount = pages,
                grid = grid("desktop", defaults.desktop.grid).copy(columns = desktopColumns, rows = desktopRows),
                preventChanges = flag("desktop_prevent_changes", defaults.desktop.preventChanges),
                rounded = flag("desktop_rounded", defaults.desktop.rounded), widgetPadding = flag("desktop_widget_padding", defaults.desktop.widgetPadding)),
            search = defaults.search.copy(
                apps = flag("search_in_apps", defaults.search.apps), hiddenApps = flag("search_hidden_apps", defaults.search.hiddenApps),
                contacts = flag("search_in_contacts", defaults.search.contacts), shortcuts = flag("search_in_shortcuts", defaults.search.shortcuts),
                settings = flag("search_in_settings", defaults.search.settings), math = flag("search_in_math", defaults.search.math),
                web = flag("search_in_web", defaults.search.web), playStore = flag("search_google_play", defaults.search.playStore),
                website = flag("search_website", defaults.search.website)
            ),
            favorites = defaults.favorites.copy(showContacts = flag("favorites_show_contact", defaults.favorites.showContacts),
                grid = grid("favorites", defaults.favorites.grid), maxItems = number("favorites_max_items", defaults.favorites.maxItems),
                byUsage = flag("favorites_by_usage", defaults.favorites.byUsage), excludeDock = flag("favorites_exclude_dock", defaults.favorites.excludeDock),
                excludeFolders = flag("favorites_exclude_folders", defaults.favorites.excludeFolders)),
            folders = defaults.folders.copy(labels = flag("folder_show_text", defaults.folders.labels)),
            badges = defaults.badges.copy(enabled = flag("badge_show", defaults.badges.enabled), color = text("badge_color", defaults.badges.color),
                counts = flag("badge_counts", defaults.badges.counts),
                style = boolean("badge_counts")?.let { if (it) "Count" else "Dot" } ?: defaults.badges.style,
                scale = scale("badge_scale", defaults.badges.scale)),
            appearance = defaults.appearance.copy(accent = text("accent_color", defaults.appearance.accent),
                iconPack = text("icon_pack", defaults.appearance.iconPack), dim = scale("background_dim", defaults.appearance.dim)),
            behavior = defaults.behavior.copy(lockRotation = flag("lock_rotation", defaults.behavior.lockRotation),
                showStatusBar = flag("show_status_bar", defaults.behavior.showStatusBar), returnHome = flag("return_home", defaults.behavior.returnHome),
                wallpaperScroll = text("wallpaper_scroll", defaults.behavior.wallpaperScroll),
                wallpaperAlignment = text("wallpaper_alignment", defaults.behavior.wallpaperAlignment)),
            navigation = defaults.navigation.copy(infinite = flag("screen_infinite_scrolling", defaults.navigation.infinite))
        )
    }
}
