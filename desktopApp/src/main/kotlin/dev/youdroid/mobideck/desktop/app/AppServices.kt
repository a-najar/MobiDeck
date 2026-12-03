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
import dev.youdroid.mobideck.desktop.server.strip.EMPTY_STRIP
import dev.youdroid.mobideck.desktop.server.strip.RegionSource
import dev.youdroid.mobideck.desktop.server.strip.StripApi
import dev.youdroid.mobideck.desktop.server.strip.StripPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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
    /** Phase 3 STRIP-FOLLOW: the Touch strip preview; default none (an empty, disabled strip). */
    val strip: StripApi = NoStripApi,
    // Phase 4: each agent wires its own slot in CompanionFactory.kt.
    /** Phase 4 CLIPBOARD: the history switch + items (memory only); null = not available. */
    val clipboardHistory: dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryStore? = null,
    /** Phase 4 RELAY-ENDPOINT: peers, transfers, receive settings; default none. */
    val relay: dev.youdroid.mobideck.desktop.server.relay.RelayApi = dev.youdroid.mobideck.desktop.server.relay.NoRelayApi(),
    /** Phase 4 RELAY-ENDPOINT: the native file picker ("Send files…"); null = none (tests). */
    val filePicker: dev.youdroid.mobideck.desktop.server.files.FilePicker? = null,
    // Phase 5: WEBCAM-UI reads it; CAMERA-CORE makes `companion.webcam` real.
    /** Phase 5: the Webcam card's status and the "MobiDeck Webcam" window's frames; default none (no card). */
    val webcam: dev.youdroid.mobideck.desktop.server.camera.WebcamApi = dev.youdroid.mobideck.desktop.server.camera.NoWebcamApi,
    /** Phase 5 (the Webcam card's "Copy URL"): puts text on the OS clipboard, off the UI thread; true when written. Default: nothing copied. */
    val copyText: suspend (String) -> Boolean = { false },
    // Phase 6: FOUNDATION's slots; each agent wires its own in CompanionFactory.kt and appends new slots below.
    /** Phase 6: the release channel and version this build was packaged as. */
    val build: BuildInfo = BuildInfo.DEV,
    /** Phase 6 SIGNING-EXTENSION: the embedded Camera Extension's activation (the Webcam card); default unsupported. */
    val systemExtension: dev.youdroid.mobideck.desktop.server.camera.SystemExtensionActivator =
        dev.youdroid.mobideck.desktop.server.camera.NoSystemExtensionActivator(),
    /** Phase 6 LOGIN-SWITCH: the first-run note about the Electron app's files in the shared data folder; default none. */
    val migration: dev.youdroid.mobideck.desktop.server.migration.MigrationNotes = dev.youdroid.mobideck.desktop.server.migration.NoMigrationNotes,
    // Phase 7: FOUNDATION's slots; each agent wires its own in CompanionFactory.kt and appends new slots below.
    /** Phase 7 WIN-PACKAGING: the inbound rule for the server port (first-run check, elevated add on consent); default none needed. */
    val firewall: dev.youdroid.mobideck.desktop.server.firewall.Firewall = dev.youdroid.mobideck.desktop.server.firewall.NoFirewall,
    /** Phase 7 WIN-PACKAGING: the rule [firewall] is asked about (channel, port, packaged launcher); null = no firewall row or prompt. */
    val firewallRule: dev.youdroid.mobideck.desktop.server.firewall.FirewallRule? = null,
    /** Phase 7 WIN-PACKAGING: which first-run firewall prompts were answered (once per rule); default in memory. */
    val firewallPrompts: dev.youdroid.mobideck.desktop.app.firewall.FirewallPrompts = dev.youdroid.mobideck.desktop.app.firewall.InMemoryFirewallPrompts(),
)

/** No strip service (tests that don't need one): an empty preview, nothing to hold. */
object NoStripApi : StripApi {
    override val preview: StateFlow<StripPreview> = MutableStateFlow(StripPreview(EMPTY_STRIP, RegionSource.Disabled, watching = false))

    override fun holdPreview(active: Boolean) = Unit
}
