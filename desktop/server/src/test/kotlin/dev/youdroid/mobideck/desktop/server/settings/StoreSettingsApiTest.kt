package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeAccessibilityPermission
import dev.youdroid.mobideck.desktop.server.fakes.FakeLoginItem
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class StoreSettingsApiTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun TestScope.api(
        store: InMemorySettingsStore,
        platform: Platform = Platform.Mac,
        permission: FakeAccessibilityPermission = FakeAccessibilityPermission(),
        login: FakeLoginItem = FakeLoginItem(),
        changed: () -> Unit = {},
    ) = StoreSettingsApi(store, platform, permission, login, { "Terminal" }, { changed() }, StandardTestDispatcher(testScheduler))

    @Test
    fun `remote input changes are saved keeping unknown keys and announced`() = runTest {
        val store = InMemorySettingsStore(JsonDocument.Present(json("""{"remoteInput":{"enabled":false,"x":1},"future":true}""")))
        var changes = 0
        val api = api(store) { changes++ }
        api.load()

        assertEquals(SettingsResult.Saved, api.setRemoteInput(true))
        assertEquals(SettingsResult.Saved, api.setPointerSpeed(9.0))

        assertEquals(json("""{"future":true,"clipboardHistory":{"enabled":false,"maxItems":8},"remoteInput":{"x":1,"enabled":true,"pointerSpeed":4}}"""), (store.document as JsonDocument.Present).json)
        assertEquals(DesktopSettings(remoteInputEnabled = true, pointerSpeed = 4.0), api.settings.value)
        assertEquals(2, changes)
    }

    @Test
    fun `a broken settings file is reported and never overwritten`() = runTest {
        val store = InMemorySettingsStore(JsonDocument.Present(json("""{"remoteInput":{"enabled":"yes"}}""")))
        val api = api(store)
        api.load()
        assertIs<SettingsResult.Failed>(api.setRemoteInput(true))
        assertEquals(0, store.writes)
        assertEquals(false, api.settings.value.problem == null)
    }

    @Test
    fun `accessibility shows the grant and the responsible app on macOS only`() = runTest {
        val permission = FakeAccessibilityPermission(trusted = false)
        val api = api(InMemorySettingsStore(), permission = permission)
        api.load()
        assertEquals(AccessibilityState(AccessibilityGrant.NotGranted, "Terminal"), api.accessibility.value)
        permission.trusted = true
        api.refreshAccessibility()
        assertEquals(AccessibilityGrant.Granted, api.accessibility.value.grant)
        api.requestAccessibility()
        assertEquals(1, permission.opened)

        val windows = api(InMemorySettingsStore(), platform = Platform.Windows)
        windows.load()
        assertEquals(AccessibilityGrant.NotRequired, windows.accessibility.value.grant)
    }

    @Test
    fun `asking for access re-checks the grant (the prompt may be answered at once)`() = runTest {
        val permission = FakeAccessibilityPermission(trusted = false)
        val api = api(InMemorySettingsStore(), permission = permission)
        api.load()
        permission.trusted = true
        api.requestAccessibility()
        assertEquals(AccessibilityState(AccessibilityGrant.Granted, "Terminal"), api.accessibility.value)
    }

    @Test
    fun `an unknown grant stays unknown, the default app name is MobiDeck`() = runTest {
        val api = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, FakeAccessibilityPermission(trusted = null), io = StandardTestDispatcher(testScheduler))
        assertEquals(AccessibilityGrant.Unknown, api.accessibility.value.grant)
        api.refreshAccessibility()
        assertEquals(AccessibilityState(AccessibilityGrant.Unknown, "MobiDeck"), api.accessibility.value)
    }

    @Test
    fun `start at login failures are reported, not thrown`() = runTest {
        val unavailable = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = UnavailableLoginItem("Not here."), io = StandardTestDispatcher(testScheduler))
        assertEquals(SettingsResult.Failed("Not here."), unavailable.setStartAtLogin(true))
        assertEquals(false, unavailable.settings.value.startAtLogin)

        val broken = object : LoginItem {
            override fun isEnabled() = false

            override fun setEnabled(enabled: Boolean) = throw java.io.IOException("read-only")
        }
        val api = StoreSettingsApi(InMemorySettingsStore(), Platform.Mac, loginItem = broken, io = StandardTestDispatcher(testScheduler))
        assertEquals(SettingsResult.Failed("Cannot change start at login: read-only"), api.setStartAtLogin(true))
    }

    @Test
    fun `a failed save does not announce a change`() = runTest {
        val store = InMemorySettingsStore(JsonDocument.Present(json("""{"remoteInput":{"enabled":"yes"}}""")))
        var changes = 0
        val api = api(store) { changes++ }
        assertIs<SettingsResult.Failed>(api.setPointerSpeed(2.0))
        assertEquals(0, changes)
    }

    @Test
    fun `start at login goes through the login item`() = runTest {
        val login = FakeLoginItem()
        val api = api(InMemorySettingsStore(), login = login)
        assertEquals(SettingsResult.Saved, api.setStartAtLogin(true))
        assertEquals(true, login.on)
        assertEquals(true, api.settings.value.startAtLogin)
    }
}
