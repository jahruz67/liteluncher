package dev.liteluncher

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import dev.liteluncher.data.LauncherState
import dev.liteluncher.data.LauncherBackup
import dev.liteluncher.data.LayoutArea
import dev.liteluncher.data.MAX_SAVED_SHORTCUTS
import dev.liteluncher.data.MAX_SAVED_WIDGETS
import dev.liteluncher.data.PinnedShortcut
import dev.liteluncher.data.SearchEngine
import dev.liteluncher.data.layoutKey
import dev.liteluncher.data.layoutSpace
import dev.liteluncher.data.desktopObstacles
import dev.liteluncher.platform.SystemActions
import dev.liteluncher.platform.WidgetController
import dev.liteluncher.platform.WidgetGrid
import dev.liteluncher.ui.LauncherApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model: LauncherViewModel by viewModels()
    private lateinit var widgets: WidgetController
    private var homeSignal by mutableIntStateOf(0)
    private var permissionSignal by mutableIntStateOf(0)
    private var voiceQuery by androidx.compose.runtime.mutableStateOf("")

    private val contactsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionSignal++
        if (!it) toast("Contact access is off. You can enable it in Android app settings.")
    }
    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) model.viewModelScope.launch {
            var missingIcons = 0
            val appContext = applicationContext
            runCatching {
                val json = model.store.exportJson()
                withContext(Dispatchers.IO) {
                    val portable = LauncherBackup.portableIcons(appContext, json) { missingIcons = it }
                    appContext.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(portable) }
                        ?: error("Cannot open the selected document")
                }
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, if (missingIcons == 0) "Launcher backup saved" else "Backup saved; $missingIcons unavailable custom icons omitted", Toast.LENGTH_SHORT).show()
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, it.message ?: "Backup failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.viewModelScope.launch {
            val appContext = applicationContext
            runCatching {
                val json = withContext(Dispatchers.IO) {
                    appContext.contentResolver.openInputStream(uri)?.use { stream ->
                        LauncherBackup.read(stream)
                    } ?: error("Cannot read the selected document")
                }
                model.store.importJson(json).getOrThrow()
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    val message = if (model.store.state.value.pendingWidgets.isEmpty()) "Layout restored"
                    else "Layout restored. Tap saved widget placeholders to reconnect widgets."
                    Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, it.message ?: "This backup could not be restored", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private val voiceSearch = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val recognized = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS).orEmpty()
            voiceQuery = SearchEngine.limitQuery(recognized.firstOrNull { it.isNotBlank() }.orEmpty())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        widgets = WidgetController(this, onAdded = { item, completed ->
            model.viewModelScope.launch {
                // Resolve the resource handoff even if the ViewModel is cleared mid-save.
                withContext(NonCancellable) {
                    val saved = runCatching {
                        model.store.updateAndAwait { state ->
                            require(!state.prefs.desktop.preventChanges) { "Desktop is locked" }
                            val columns = state.prefs.desktop.columns
                            val rows = state.prefs.desktop.rows
                            val width = item.columns
                            val height = item.rows
                            require(width in 1..columns && height in 1..rows) { "This widget no longer fits the desktop grid" }
                            val others = state.widgets.filterNot { it.id == item.id }
                            require(others.size < MAX_SAVED_WIDGETS) { "The widget limit has been reached. Remove a widget first." }
                            require(item.page in 0 until state.prefs.desktop.pageCount) { "This desktop page is no longer available" }
                            val blocked = state.desktopObstacles().filter { it.page == item.page }
                            val visibleWidgets = WidgetGrid.arrange(others.filter { it.page == item.page }, columns, rows, blocked).placed
                            val occupied = visibleWidgets + blocked.filter { item.restoreKey.isEmpty() || it.restoreKey != item.restoreKey }
                            if (item.restoreKey.isNotEmpty()) {
                                require(state.pendingWidgets.any { it.key == item.restoreKey && it.location().copy(id = item.id) == item }) {
                                    "This saved widget placeholder has changed. Select it and try again."
                                }
                            }
                            val placed = if (item.restoreKey.isNotBlank()) item.takeIf { WidgetGrid.fits(it, occupied, columns, rows) }
                                else WidgetGrid.place(item, occupied, columns, rows)
                            requireNotNull(placed) { "The widget canvas is full. Resize or remove a widget first." }
                            state.copy(widgets = others + placed,
                                pendingWidgets = state.pendingWidgets.filterNot { it.key == item.restoreKey })
                        }.getOrThrow()
                    }
                    saved.onFailure {
                        toast(it.message ?: "The widget could not be saved")
                    }
                    completed(saved.getOrNull()?.widgets?.firstOrNull { it.id == item.id })
                }
            }
        }, onRollbackAdded = { item, completed ->
            model.viewModelScope.launch {
                withContext(NonCancellable) {
                    val removed = runCatching {
                        model.store.updateAndAwait { state ->
                            state.copy(widgets = state.widgets.filterNot { it.id == item.id })
                        }.getOrThrow()
                    }
                    completed(removed.isSuccess)
                    if (removed.isFailure) toast("Could not remove the widget after its pin request expired.")
                }
            }
        })
        setContent {
            LauncherApp(
                model = model, widgets = widgets, homeSignal = homeSignal, permissionSignal = permissionSignal,
                voiceQuery = voiceQuery, onConsumeVoice = { voiceQuery = "" },
                onVoice = {
                    runCatching {
                        voiceSearch.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Search your launcher")
                        })
                    }.onFailure { toast("Install a voice recognition service to use voice search") }
                },
                onContacts = { contactsPermission.launch(Manifest.permission.READ_CONTACTS) },
                onExport = {
                    runCatching { exportBackup.launch("lite-luncher-backup.json") }
                        .onFailure { toast("This device has no document picker for saving a backup.") }
                },
                onImport = {
                    runCatching {
                        importBackup.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "application/zip", "application/x-zip-compressed"))
                    }.onFailure { toast("This device has no document picker for opening a backup.") }
                },
                onDefaultHome = { SystemActions.defaultHome(this) }
            )
        }
        handlePin(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handlePin(intent) && intent.action == Intent.ACTION_MAIN) homeSignal++
    }

    private fun handlePin(intent: Intent): Boolean = widgets.acceptPin(intent, shortcutError = { shortcut ->
        if (!model.store.snapshotLoaded.value) "Launcher preferences are unavailable. Try adding the shortcut again shortly."
        else shortcutPinError(model.store.state.value, shortcut)
    }) { shortcut, accept ->
        model.viewModelScope.launch {
            var inserted = false
            val saved = model.store.updateAndAwait { state ->
                val failure = shortcutPinError(state, shortcut)
                require(failure == null) { failure.orEmpty() }
                if (state.hasHomeShortcut(shortcut)) state else {
                    inserted = true
                    state.copy(shortcuts = state.shortcuts + shortcut.copy(container = "home"))
                }
            }.getOrElse {
                toast(it.message ?: "The shortcut could not be saved")
                return@launch
            }
            if (!accept()) {
                if (inserted) {
                    val entry = saved.shortcuts.firstOrNull { it.container == "home" && it.layoutKey == shortcut.layoutKey }
                    if (entry != null) {
                        model.store.updateAndAwait { it.copy(shortcuts = it.shortcuts - entry) }
                            .onFailure { toast("Could not remove the shortcut after its pin request expired.") }
                    }
                }
                toast("The shortcut pin request expired or was refused.")
            }
        }
    }

    private fun shortcutPinError(state: LauncherState, shortcut: PinnedShortcut): String? {
        if (state.prefs.home.preventChanges) return "Home is locked"
        if (state.hasHomeShortcut(shortcut)) return null
        if (state.shortcuts.size >= MAX_SAVED_SHORTCUTS) return "The shortcut limit has been reached."
        return if (state.layoutSpace(LayoutArea.HOME) == 0) "Home is full. Remove an entry or increase the grid size." else null
    }

    private fun LauncherState.hasHomeShortcut(shortcut: PinnedShortcut): Boolean =
        shortcuts.any { it.container == "home" && it.layoutKey == shortcut.layoutKey }

    @Suppress("DEPRECATION")
    @Deprecated("Use the Activity Result API instead.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (::widgets.isInitialized && widgets.onActivityResult(requestCode, resultCode, data)) return
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume()
        model.apps.refresh()
        permissionSignal++
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
