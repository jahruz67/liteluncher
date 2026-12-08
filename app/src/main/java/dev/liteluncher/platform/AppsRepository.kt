package dev.liteluncher.platform

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.text.Collator
import java.time.LocalDate
import java.util.concurrent.FutureTask

data class AppEntry(
    val key: String,
    val packageName: String,
    val label: String,
    val component: ComponentName,
    val user: UserHandle
) {
    val badgeKey: String get() = "$packageName|${key.substringAfterLast('|')}"
}

data class ContactEntry(val id: String, val name: String, val lookupUri: String)

data class NativeShortcut(
    val id: String,
    val packageName: String,
    val label: String,
    val user: UserHandle,
    val activity: ComponentName? = null
)

/** Launcher identities are flattened component names followed by | and the user's serial. */
class AppsRepository(context: Context) : AutoCloseable {
    var onShortcutLaunched: ((String) -> Unit)? = null
    private val context = context.applicationContext
    private val launcher = requireNotNull(this.context.getSystemService(LauncherApps::class.java))
    private val users = requireNotNull(this.context.getSystemService(UserManager::class.java))
    private val packages = this.context.packageManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableApps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = mutableApps.asStateFlow()
    @Volatile private var activityInfo = emptyMap<String, LauncherActivityInfo>()
    private val mutableIconRevision = MutableStateFlow(0L)
    val iconRevision: StateFlow<Long> = mutableIconRevision.asStateFlow()
    private val mutableShortcutRevision = MutableStateFlow(0L)
    val shortcutRevision: StateFlow<Long> = mutableShortcutRevision.asStateFlow()
    val badges: StateFlow<Map<String, Int>> = LauncherNotificationService.counts
    private val refreshLock = Any()
    private val shortcutSync = Mutex()
    private val refreshRequests = Channel<Long>(Channel.CONFLATED)
    private var refreshGeneration = 0L
    private var iconGeneration = 0L
    private var iconConfiguration = Configuration(this.context.resources.configuration)
    private var iconDate = LocalDate.now()
    @Volatile private var closed = false
    private var callbackRegistered = false
    private var receiverRegistered = false
    data class IconPackInfo(
        val mappings: Map<String, String> = emptyMap(),
        val iconBack: String? = null,
        val iconMask: String? = null,
        val iconUpon: String? = null,
        val scale: Float = 1f
    )
    private val iconMappings = mutableMapOf<String, FutureTask<IconPackInfo>>()
    internal val imageLoader = IconBitmapLoader(this.context)

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageAdded(packageName: String, user: UserHandle) = invalidate()
        override fun onPackageRemoved(packageName: String, user: UserHandle) = invalidate()
        override fun onPackageChanged(packageName: String, user: UserHandle) = invalidate()
        override fun onPackagesAvailable(packages: Array<out String>, user: UserHandle, replacing: Boolean) = invalidate()
        override fun onPackagesUnavailable(packages: Array<out String>, user: UserHandle, replacing: Boolean) = invalidate()
        override fun onPackagesSuspended(packages: Array<out String>, user: UserHandle) = invalidate()
        override fun onPackagesUnsuspended(packages: Array<out String>, user: UserHandle) = invalidate()
        override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) {
            synchronized(refreshLock) {
                if (!closed) mutableShortcutRevision.value++
            }
        }
    }

    private val profileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                    synchronized(refreshLock) { if (!closed && iconDate != LocalDate.now()) invalidateIconsLocked() }
                }
                else -> invalidate()
            }
        }
    }

    init {
        scope.launch {
            for (generation in refreshRequests) loadApps(generation)
        }
        callbackRegistered = runCatching {
            launcher.registerCallback(callback, Handler(Looper.getMainLooper()))
            true
        }.getOrDefault(false)
        receiverRegistered = runCatching {
            ContextCompat.registerReceiver(this.context, profileReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_MANAGED_PROFILE_ADDED)
                addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED)
                addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
                addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
                addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
                addAction(Intent.ACTION_USER_UNLOCKED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }, ContextCompat.RECEIVER_EXPORTED)
            true
        }.getOrDefault(false)
        refresh()
    }

    private fun invalidate() {
        synchronized(refreshLock) {
            if (closed) return
            invalidateIconsLocked()
            mutableShortcutRevision.value++
            refreshRequests.trySend(++refreshGeneration).getOrThrow()
        }
    }

    fun refresh() {
        synchronized(refreshLock) {
            if (closed) return
            if (!callbackRegistered || !receiverRegistered || iconConfiguration != context.resources.configuration ||
                iconDate != LocalDate.now()) {
                invalidateIconsLocked()
            }
            refreshRequests.trySend(++refreshGeneration).getOrThrow()
        }
    }

    private fun invalidateIconsLocked() {
        synchronized(iconMappings) { iconMappings.clear() }
        iconConfiguration = Configuration(context.resources.configuration)
        iconDate = LocalDate.now()
        imageLoader.clear()
        mutableIconRevision.value = ++iconGeneration
    }

    private fun loadApps(generation: Long) {
        val loadedInfo = mutableMapOf<String, LauncherActivityInfo>()
        val entries = accessibleProfiles().flatMap { user ->
            val serial = runCatching { users.getSerialNumberForUser(user) }.getOrDefault(-1L)
            if (serial < 0) emptyList() else runCatching {
                launcher.getActivityList(null, user).mapNotNull { info ->
                    if (info.componentName.packageName == context.packageName) return@mapNotNull null
                    val key = key(info.componentName, serial)
                    loadedInfo[key] = info
                    AppEntry(
                        key, info.componentName.packageName,
                        info.label?.toString().orEmpty().ifBlank { info.componentName.packageName },
                        info.componentName, user
                    )
                }
            }.getOrDefault(emptyList())
        }
        val collator = Collator.getInstance()
        val sorted = entries.distinctBy { it.key }.sortedWith { a, b ->
            collator.compare(a.label, b.label).takeIf { it != 0 } ?: a.key.compareTo(b.key)
        }
        synchronized(refreshLock) {
            if (!closed && generation == refreshGeneration) {
                activityInfo = loadedInfo
                mutableApps.value = sorted
            }
        }
    }

    /** Search all represented apps with one shortcut query per user profile. */
    fun shortcuts(apps: List<AppEntry>, limit: Int = Int.MAX_VALUE): List<NativeShortcut> {
        if (limit <= 0 || !runCatching { launcher.hasShortcutHostPermission() }.getOrDefault(false)) return emptyList()
        val representatives = apps.map { it.packageName to it.user }.distinct()
        val packages = representatives.toSet()
        val activities = apps.mapTo(hashSetOf()) { it.component to it.user }
        val matches = representatives.map { it.second }.distinct().filter(::profileAvailable).flatMap { user ->
            runCatching {
                launcher.getShortcuts(LauncherApps.ShortcutQuery().apply {
                    setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                }, user).orEmpty().filter { shortcut ->
                    shortcut.isEnabled && (shortcut.`package` to user) in packages &&
                        (shortcut.isPinned || shortcut.activity == null || (shortcut.activity to user) in activities)
                }
            }.getOrDefault(emptyList())
        }.groupBy { it.`package` to it.userHandle }
        return representatives.asSequence().flatMap { identity ->
            matches[identity].orEmpty().sortedBy { it.rank }.asSequence().map {
                NativeShortcut(it.id, it.`package`,
                    it.shortLabel?.toString() ?: it.longLabel?.toString() ?: it.id, it.userHandle, it.activity)
            }
        }.distinctBy { Triple(it.packageName, it.id, it.user) }.take(limit).toList()
    }

    private fun accessibleProfiles(): List<UserHandle> = runCatching {
        users.userProfiles.filter { user ->
            runCatching { users.isUserUnlocked(user) && !users.isQuietModeEnabled(user) }.getOrDefault(false)
        }
    }.getOrDefault(emptyList())

    private fun profileAvailable(user: UserHandle): Boolean = runCatching {
        users.userProfiles.contains(user) && users.isUserUnlocked(user) && !users.isQuietModeEnabled(user)
    }.getOrDefault(false)

    fun launch(app: AppEntry): Boolean {
        if (!profileAvailable(app.user)) {
            SystemActions.error(context, "Unlock this app's profile first.")
            return false
        }
        return runCatching {
            launcher.startMainActivity(app.component, app.user, null, null)
            true
        }.getOrElse {
            SystemActions.error(context, "This app is unavailable or its profile is locked.")
            false
        }
    }

    fun appInfo(app: AppEntry) {
        if (!profileAvailable(app.user)) {
            SystemActions.error(context, "Unlock this app's profile first.")
            return
        }
        if (runCatching {
            launcher.startAppDetailsActivity(app.component, app.user, null, null)
        }.isSuccess) return
        // A personal-profile settings fallback must never be used for another user.
        if (app.user == Process.myUserHandle()) {
            SystemActions.open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", app.packageName, null)))
        } else SystemActions.error(context, "App information is unavailable for this profile.")
    }

    fun uninstall(app: AppEntry) {
        if (!profileAvailable(app.user)) {
            SystemActions.error(context, "Unlock this app's profile first.")
            return
        }
        SystemActions.open(context, Intent(Intent.ACTION_DELETE,
            Uri.fromParts("package", app.packageName, null))
            .putExtra("android.intent.extra.USER", app.user))
    }

    fun shortcuts(app: AppEntry): List<NativeShortcut> {
        if (!profileAvailable(app.user)) return emptyList()
        return runCatching {
            if (!launcher.hasShortcutHostPermission()) return emptyList()
            launcher.getShortcuts(LauncherApps.ShortcutQuery().apply {
                setPackage(app.packageName)
                setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            }, app.user).orEmpty().filter { it.isEnabled && (it.activity == null || it.activity == app.component) }.sortedBy { it.rank }.map {
                NativeShortcut(it.id, it.`package`,
                    it.shortLabel?.toString() ?: it.longLabel?.toString() ?: it.id, it.userHandle, it.activity)
            }
        }.getOrDefault(emptyList())
    }

    fun launchShortcut(shortcut: NativeShortcut): Boolean {
        if (!profileAvailable(shortcut.user)) {
            SystemActions.error(context, "Unlock this shortcut's profile first.")
            return false
        }
        if (runCatching { launcher.startShortcut(shortcut.packageName, shortcut.id, null, null, shortcut.user) }.isFailure) {
            SystemActions.error(context, "This shortcut is no longer available.")
            return false
        }
        mutableApps.value.firstOrNull { it.packageName == shortcut.packageName && it.user == shortcut.user }
            ?.let { app -> runCatching { onShortcutLaunched?.invoke(app.key) } }
        return true
    }

    suspend fun syncShortcutPins(shortcuts: List<dev.liteluncher.data.PinnedShortcut>): Boolean = withContext(Dispatchers.IO) {
        shortcutSync.withLock { reconcileShortcutPins(shortcuts) }
    }

    private fun reconcileShortcutPins(shortcuts: List<dev.liteluncher.data.PinnedShortcut>): Boolean = runCatching {
        check(launcher.hasShortcutHostPermission())
        var allSucceeded = true
        val byUser = shortcuts.groupBy { it.userSerial }
        accessibleProfiles().forEach { user ->
            val serial = users.getSerialNumberForUser(user)
            if (serial < 0) {
                allSucceeded = false
                return@forEach
            }
            val desired = byUser[serial].orEmpty().groupBy({ it.packageName }, { it.id })
            val existing = runCatching {
                launcher.getShortcuts(LauncherApps.ShortcutQuery().apply {
                    setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                }, user).orEmpty().groupBy({ it.`package` }, { it.id })
            }.getOrElse {
                allSucceeded = false
                return@forEach
            }
            for (pkg in existing.keys + desired.keys) {
                val ids = desired[pkg].orEmpty().toSet()
                if (ids != existing[pkg].orEmpty().toSet()) {
                    runCatching { launcher.pinShortcuts(pkg, ids.toList(), user) }
                        .onFailure { allSucceeded = false }
                }
            }
        }
        allSucceeded
    }.getOrDefault(false)

    /** Requires the caller to request READ_CONTACTS; queries stay in the current profile. */
    fun contacts(query: String = "", limit: Int = Int.MAX_VALUE): List<ContactEntry> {
        if (limit <= 0) return emptyList()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val uri = if (query.isBlank()) ContactsContract.Contacts.CONTENT_URI else Uri.withAppendedPath(
            ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(query.trim()))
        return runCatching {
            val result = mutableListOf<ContactEntry>()
            context.contentResolver.query(uri, CONTACT_COLUMNS,
                null, null, "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC")?.use { cursor ->
                while (result.size < limit && cursor.moveToNext()) {
                    readContact(cursor)?.let(result::add)
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    internal fun pinnedContacts(references: List<String>): List<Pair<String, ContactEntry>> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        return references.mapNotNull { reference ->
            val contact = runCatching {
                context.contentResolver.query(Uri.parse(reference), CONTACT_COLUMNS, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) readContact(cursor) else null
                }
            }.getOrNull()
            contact?.let { reference to it }
        }
    }

    private fun readContact(cursor: Cursor): ContactEntry? {
        val id = cursor.getLong(0)
        val name = cursor.getString(1).orEmpty().ifBlank { "Unnamed contact" }
        val lookup = cursor.getString(2) ?: return null
        val url = ContactsContract.Contacts.getLookupUri(id, lookup) ?: return null
        return ContactEntry(id.toString(), name, url.toString())
    }

    /** Foreground milliseconds during the last seven days. Android only exposes this user's usage. */
    fun usage(): Map<String, Long> = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return@runCatching emptyMap<String, Long>()
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        if (mode != AppOpsManager.MODE_ALLOWED) return@runCatching emptyMap<String, Long>()
        val now = System.currentTimeMillis()
        val usageManager = context.getSystemService(UsageStatsManager::class.java) ?: return@runCatching emptyMap<String, Long>()
        val totals = usageManager.queryAndAggregateUsageStats(now - 7L * 24 * 60 * 60 * 1000, now)
        apps.value.filter { it.user == Process.myUserHandle() }.associate { app ->
            app.key to (totals[app.packageName]?.totalTimeInForeground ?: 0L)
        }
    }.getOrDefault(emptyMap())

    private data class IconBitmapKey(val app: String, val pack: String, val adaptive: Boolean)

    fun cachedIconBitmap(app: AppEntry, iconPack: String, forceAdaptive: Boolean = false): Bitmap? =
        imageLoader.cached(IconBitmapKey(app.key, iconPack, forceAdaptive))

    fun iconBitmap(app: AppEntry, iconPack: String, forceAdaptive: Boolean = false): Bitmap? =
        imageLoader.load(IconBitmapKey(app.key, iconPack, forceAdaptive)) {
            runCatching {
                val drawable = icon(app, iconPack, badged = !forceAdaptive) ?: return@runCatching null
                if (!forceAdaptive) drawable.toBitmap(168, 168)
                else {
                    val bitmap = imageLoader.adaptive(drawable)
                    // Badge after adaptation so work-profile badges are not enlarged with the artwork.
                    packages.getUserBadgedIcon(BitmapDrawable(context.resources, bitmap), app.user).toBitmap(168, 168)
                }
            }.getOrNull()
        }

    fun icon(app: AppEntry, iconPack: String = "", badged: Boolean = true): Drawable? {
        if (!profileAvailable(app.user)) return null
        if (iconPack.isNotBlank()) {
            val themed = runCatching {
                val resources = packages.getResourcesForApplication(iconPack)
                val mappingTask = synchronized(iconMappings) {
                    iconMappings.getOrPut(iconPack) { FutureTask { readIconMappings(iconPack) } }
                }
                val packInfo = try {
                    mappingTask.run()
                    mappingTask.get()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@runCatching null
                } catch (_: java.util.concurrent.ExecutionException) {
                    synchronized(iconMappings) {
                        if (iconMappings[iconPack] === mappingTask) iconMappings.remove(iconPack)
                    }
                    null
                }
                val mapping = packInfo?.mappings.orEmpty()
                val name = mapping[app.component.flattenToString()]
                val id = name?.let { resources.getIdentifier(it.substringAfterLast('/'), "drawable", iconPack) } ?: 0
                if (id != 0) resources.getDrawable(id, null).let { if (badged) packages.getUserBadgedIcon(it, app.user) else it }
                else if (packInfo != null && (packInfo.iconBack != null || packInfo.iconMask != null || packInfo.iconUpon != null)) {
                    val baseDrawable = activityIcon(app, badged = false)
                    val backId = packInfo.iconBack?.let { resources.getIdentifier(it.substringAfterLast('/'), "drawable", iconPack) } ?: 0
                    val maskId = packInfo.iconMask?.let { resources.getIdentifier(it.substringAfterLast('/'), "drawable", iconPack) } ?: 0
                    val uponId = packInfo.iconUpon?.let { resources.getIdentifier(it.substringAfterLast('/'), "drawable", iconPack) } ?: 0
                    if (baseDrawable != null) {
                        val size = 192
                        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bmp)
                        if (backId != 0) resources.getDrawable(backId, null).apply {
                            setBounds(0, 0, size, size)
                            draw(canvas)
                        }
                        val s = packInfo.scale.coerceIn(0.2f, 1f)
                        val inset = ((1f - s) * size / 2f).toInt()
                        val layer = canvas.saveLayer(inset.toFloat(), inset.toFloat(), (size - inset).toFloat(), (size - inset).toFloat(), null)
                        baseDrawable.setBounds(inset, inset, size - inset, size - inset)
                        baseDrawable.draw(canvas)
                        if (maskId != 0) {
                            val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                            val maskCanvas = Canvas(mask)
                            resources.getDrawable(maskId, null).apply { setBounds(inset, inset, size - inset, size - inset); draw(maskCanvas) }
                            canvas.drawBitmap(mask, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                            })
                            mask.recycle()
                        }
                        canvas.restoreToCount(layer)
                        if (uponId != 0) resources.getDrawable(uponId, null).apply {
                            setBounds(0, 0, size, size)
                            draw(canvas)
                        }
                        val result = BitmapDrawable(context.resources, bmp)
                        if (badged) packages.getUserBadgedIcon(result, app.user) else result
                    } else null
                } else null
            }.getOrNull()
            if (themed != null) return themed
        }
        return activityIcon(app, badged)
    }

    private fun activityIcon(app: AppEntry, badged: Boolean): Drawable? = runCatching {
        val info = activityInfo[app.key] ?: launcher.getActivityList(app.packageName, app.user)
            .firstOrNull { it.componentName == app.component }
        val density = context.resources.displayMetrics.densityDpi
        if (badged) info?.getBadgedIcon(density) else info?.getIcon(density)
    }.getOrNull()

    fun iconPacks(): List<Pair<String, String>> = listOf(
        "org.adw.launcher.THEMES",
        "com.gau.go.launcherex.theme",
        "com.novalauncher.THEME",
        "com.teslacoilsw.launcher.THEME",
        "com.fede.launcher.THEME_ICONPACK",
        "com.anddoes.launcher.THEME"
    ).flatMap { action -> runCatching {
            @Suppress("DEPRECATION")
            packages.queryIntentActivities(Intent(action), 0)
                .map { it.activityInfo.packageName to it.loadLabel(packages).toString() }
        }.getOrDefault(emptyList()) }.distinctBy { it.first }.sortedBy { it.second.lowercase() }

    private fun readIconMappings(packageName: String): IconPackInfo {
        val resources = packages.getResourcesForApplication(packageName)
        val xmlId = resources.getIdentifier("appfilter", "xml", packageName)
        fun parse(parser: XmlPullParser): IconPackInfo {
            val result = mutableMapOf<String, String>()
            val calendarIcons = mutableMapOf<String, String>()
            val day = LocalDate.now().dayOfMonth
            var iconBack: String? = null
            var iconMask: String? = null
            var iconUpon: String? = null
            var scale = 1f
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "item" -> {
                            val raw = parser.getAttributeValue(null, "component").orEmpty()
                            val drawable = parser.getAttributeValue(null, "drawable").orEmpty()
                            val component = ComponentName.unflattenFromString(raw.removePrefix("ComponentInfo{").removeSuffix("}"))
                            if (component != null && drawable.isNotBlank()) {
                                result[component.flattenToString()] = drawable
                            }
                        }
                        "calendar" -> {
                            val raw = parser.getAttributeValue(null, "component").orEmpty()
                            val prefix = parser.getAttributeValue(null, "prefix").orEmpty()
                            val component = ComponentName.unflattenFromString(raw.removePrefix("ComponentInfo{").removeSuffix("}"))
                            if (component != null && prefix.isNotBlank()) {
                                val candidate = "$prefix$day"
                                val id = resources.getIdentifier(candidate, "drawable", packageName)
                                val drawable = if (id != 0) candidate else parser.getAttributeValue(null, "drawable").orEmpty()
                                if (drawable.isNotBlank()) {
                                    calendarIcons[component.flattenToString()] = drawable
                                }
                            }
                        }
                        "iconback" -> if (iconBack == null) iconBack = parser.getAttributeValue(null, "img1")
                        "iconmask" -> if (iconMask == null) iconMask = parser.getAttributeValue(null, "img1")
                        "iconupon" -> if (iconUpon == null) iconUpon = parser.getAttributeValue(null, "img1")
                        "scale" -> scale = parser.getAttributeValue(null, "factor")?.toFloatOrNull()
                            ?.takeIf { it.isFinite() } ?: scale
                    }
                }
                parser.next()
            }
            return IconPackInfo(result.apply { putAll(calendarIcons) }, iconBack, iconMask, iconUpon, scale)
        }
        return if (xmlId != 0) resources.getXml(xmlId).use(::parse) else {
            resources.assets.open("appfilter.xml").use { stream ->
                val parser = android.util.Xml.newPullParser()
                parser.setInput(stream, "UTF-8")
                parse(parser)
            }
        }
    }

    override fun close() {
        synchronized(refreshLock) { closed = true; ++refreshGeneration }
        refreshRequests.close()
        if (callbackRegistered) runCatching { launcher.unregisterCallback(callback) }
        if (receiverRegistered) runCatching { context.unregisterReceiver(profileReceiver) }
        synchronized(iconMappings) { iconMappings.clear() }
        scope.cancel()
        imageLoader.clear()
    }

    companion object {
        private val CONTACT_COLUMNS = arrayOf(
            ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ContactsContract.Contacts.LOOKUP_KEY
        )
        fun key(component: ComponentName, userSerial: Long): String = "${component.flattenToString()}|$userSerial"
    }
}
