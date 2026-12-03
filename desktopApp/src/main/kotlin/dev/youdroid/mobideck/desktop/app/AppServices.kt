package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalog
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.images.ImagesApi
import dev.youdroid.mobideck.desktop.server.pairing.QrEncoder
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesApi
import dev.youdroid.mobideck.desktop.server.settings.SettingsApi

/**
 * Every port the window talks to (all in-process, no IPC). Built by [createAppServices] with the real
 * implementations; tests and screenshots build it from the testFixtures fakes.
 */
class AppServices(
    val companion: CompanionApi,
    val editor: DeckEditorApi,
    val catalog: ActionCatalog,
    val apps: InstalledAppsApi,
    val images: ImagesApi,
    val settings: SettingsApi,
    val profiles: ProfilesApi,
    val qr: QrEncoder,
    val platform: Platform,
    /** This computer's LAN IPv4 addresses (the pairing QR while mDNS does not advertise); suspends off the UI thread. */
    val lanAddresses: suspend () -> List<String> = { emptyList() },
    /** Each time macOS refused our input or keystrokes (Accessibility); the window re-checks the grant. */
    val accessibilityBlocks: kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.emptyFlow(),
)
