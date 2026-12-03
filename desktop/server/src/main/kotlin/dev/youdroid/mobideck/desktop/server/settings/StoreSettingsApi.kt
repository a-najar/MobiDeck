package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.storage.RemoteInputSettings
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
import dev.youdroid.mobideck.desktop.server.storage.exclusively
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.desktop.server.storage.loadSettings
import dev.youdroid.mobideck.desktop.server.storage.saveSettings
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [SettingsApi] over settings.json ([saveSettings] keeps unknown keys, nested ones included) and the
 * two OS edges. A saved remote-input change is handed to the running server through
 * [onRemoteInputChanged] (`DesktopCompanion.applySettings`: re-advertise `pointer` / `keyboard`, apply
 * the speed).
 */
class StoreSettingsApi(
    private val store: SettingsStore,
    private val platform: Platform,
    private val permission: AccessibilityPermission = UnknownAccessibility,
    private val loginItem: LoginItem = UnsupportedLoginItem,
    /** The responsible app's name (see `CompanionEdges.responsibleApp`); may walk processes, called on [io]. */
    private val responsibleApp: () -> String? = { null },
    /** Called after a remote-input change was saved (the server re-advertises `pointer` / `keyboard`). */
    private val onRemoteInputChanged: suspend () -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SettingsApi {
    private val lock = Mutex()

    /** [LoginItem.adoptLegacy] runs on the first [load] only. */
    private var legacyAdopted = false
    private val mutableSettings = MutableStateFlow(DesktopSettings())
    override val settings: StateFlow<DesktopSettings> = mutableSettings.asStateFlow()

    private val mutableAccessibility = MutableStateFlow(AccessibilityState(initialGrant(), DEFAULT_APP_NAME))
    override val accessibility: StateFlow<AccessibilityState> = mutableAccessibility.asStateFlow()

    override suspend fun load() = withContext(io) {
        lock.withLock {
            val loaded = loadSettings(store)
            if (!legacyAdopted) {
                legacyAdopted = true
                runCatching { loginItem.adoptLegacy() } // the row then shows what is left
            }
            val login = readLoginItem()
            mutableSettings.value = DesktopSettings(
                remoteInputEnabled = loaded.settings.remoteInput.enabled,
                pointerSpeed = loaded.settings.remoteInput.pointerSpeed,
                startAtLogin = login.isOn(),
                problem = loaded.errors.takeIf { it.isNotEmpty() }?.let { "settings.json is invalid; showing the defaults:\n${formatErrors(it)}" },
                loginItem = login,
            )
        }
        refreshAccessibility()
    }

    override suspend fun refreshLoginItem() = withContext(io) { publishLoginItem(readLoginItem()) }

    override suspend fun openLoginItemSettings() = withContext(io) {
        runCatching { loginItem.openApprovalSettings() }
        // Allowed at once, or not: the row shows what macOS says now.
        publishLoginItem(readLoginItem())
    }

    /** The login item's state; a failing read is shown as unavailable with its reason. */
    private fun readLoginItem(): LoginItemStatus =
        runCatching { loginItem.status() }.getOrElse { LoginItemStatus.Unavailable("Cannot read start at login: ${it.message}") }

    private fun publishLoginItem(login: LoginItemStatus) = mutableSettings.update { it.copy(startAtLogin = login.isOn(), loginItem = login) }

    private fun LoginItemStatus.isOn() = this == LoginItemStatus.Enabled || this == LoginItemStatus.RequiresApproval

    override suspend fun setRemoteInput(enabled: Boolean): SettingsResult =
        updateRemoteInput { it.copy(enabled = enabled) }.also { if (it == SettingsResult.Saved) onRemoteInputChanged() }

    override suspend fun setPointerSpeed(speed: Double): SettingsResult {
        val clamped = speed.coerceIn(DesktopSettings.MIN_POINTER_SPEED, DesktopSettings.MAX_POINTER_SPEED)
        return updateRemoteInput { it.copy(pointerSpeed = clamped) }.also { if (it == SettingsResult.Saved) onRemoteInputChanged() }
    }

    override suspend fun setStartAtLogin(enabled: Boolean): SettingsResult = withContext(io) {
        val result = try {
            loginItem.setEnabled(enabled)
            SettingsResult.Saved
        } catch (e: UnsupportedOperationException) {
            SettingsResult.Failed(e.message ?: "Start at login is not available.")
        } catch (e: IOException) {
            SettingsResult.Failed("Cannot change start at login: ${e.message}")
        }
        // Also after a failure: a change can be half done (e.g. the fallback was removed).
        publishLoginItem(readLoginItem())
        result
    }

    override suspend fun refreshAccessibility() = withContext(io) {
        val grant = if (platform != Platform.Mac) {
            AccessibilityGrant.NotRequired
        } else {
            when (permission.isTrusted()) {
                true -> AccessibilityGrant.Granted
                false -> AccessibilityGrant.NotGranted
                null -> AccessibilityGrant.Unknown
            }
        }
        mutableAccessibility.value = AccessibilityState(grant, responsibleApp() ?: DEFAULT_APP_NAME)
    }

    override suspend fun requestAccessibility() {
        withContext(io) { permission.openSettings() }
        // The prompt may have been answered at once (or the grant was already there).
        refreshAccessibility()
    }

    private suspend fun updateRemoteInput(
        change: (RemoteInputSettings) -> RemoteInputSettings,
    ): SettingsResult = withContext(io) {
        lock.withLock { store.exclusively { updateLocked(change) } }
    }

    private fun updateLocked(change: (RemoteInputSettings) -> RemoteInputSettings): SettingsResult {
        val loaded = loadSettings(store)
        // Never overwrite a file the user broke by hand: that would silently drop their edit.
        if (loaded.errors.isNotEmpty()) return SettingsResult.Failed("settings.json has errors; fix it first:\n${formatErrors(loaded.errors)}")
        val next = loaded.settings.copy(remoteInput = change(loaded.settings.remoteInput))
        try {
            saveSettings(store, next)
        } catch (e: IOException) {
            return SettingsResult.Failed("Cannot save settings.json: ${e.message}")
        }
        mutableSettings.value = mutableSettings.value.copy(remoteInputEnabled = next.remoteInput.enabled, pointerSpeed = next.remoteInput.pointerSpeed, problem = null)
        return SettingsResult.Saved
    }

    private fun initialGrant() = if (platform == Platform.Mac) AccessibilityGrant.Unknown else AccessibilityGrant.NotRequired

    private companion object {
        const val DEFAULT_APP_NAME = "MobiDeck"
    }
}
