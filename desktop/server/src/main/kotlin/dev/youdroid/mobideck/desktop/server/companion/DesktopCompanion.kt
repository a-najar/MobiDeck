package dev.youdroid.mobideck.desktop.server.companion

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.DeckServer
import dev.youdroid.mobideck.desktop.server.ServerConfig
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.CommandBuilder
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import dev.youdroid.mobideck.desktop.server.api.KeyFailureNotice
import dev.youdroid.mobideck.desktop.server.api.PairedDevice
import dev.youdroid.mobideck.desktop.server.api.ServerStatus
import dev.youdroid.mobideck.desktop.server.deck.ActionExecution
import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.StructuralActionValidator
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.discovery.Discovery
import dev.youdroid.mobideck.desktop.server.follow.FrontmostApp
import dev.youdroid.mobideck.desktop.server.live.LiveSources
import dev.youdroid.mobideck.desktop.server.deck.RunOutcome
import dev.youdroid.mobideck.desktop.server.keystate.CoalescingKeyStateHub
import dev.youdroid.mobideck.desktop.server.keystate.KeyStateHub
import dev.youdroid.mobideck.desktop.server.live.CoroutineLiveTimer
import dev.youdroid.mobideck.desktop.server.live.DefaultLiveKeyService
import dev.youdroid.mobideck.desktop.server.live.LiveKeyService
import dev.youdroid.mobideck.desktop.server.live.NoLiveKeys
import dev.youdroid.mobideck.desktop.server.live.PressOutcome
import dev.youdroid.mobideck.desktop.server.strip.LevelControl
import dev.youdroid.mobideck.desktop.server.strip.NoLevelControl
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.images.DiskImagesApi
import dev.youdroid.mobideck.desktop.server.images.ImageLoader
import dev.youdroid.mobideck.desktop.server.images.ImageResolver
import dev.youdroid.mobideck.desktop.server.images.ImageSource
import dev.youdroid.mobideck.desktop.server.images.ImagesApi
import dev.youdroid.mobideck.desktop.server.images.LayoutPublisher
import dev.youdroid.mobideck.desktop.server.images.SourceContext
import dev.youdroid.mobideck.desktop.server.images.resolveUserPath
import dev.youdroid.mobideck.desktop.server.profiles.ActiveDeckSetting
import dev.youdroid.mobideck.desktop.server.profiles.DEFAULT_PROFILE_ID
import dev.youdroid.mobideck.desktop.server.profiles.DeckLibrary
import dev.youdroid.mobideck.desktop.server.profiles.DeckManager
import dev.youdroid.mobideck.desktop.server.profiles.DeckSwitcher
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesApi
import dev.youdroid.mobideck.desktop.server.profiles.SelectOutcome
import dev.youdroid.mobideck.desktop.server.profiles.SettingsActiveDeck
import dev.youdroid.mobideck.desktop.server.profiles.SingleDeckProfiles
import dev.youdroid.mobideck.desktop.server.session.SessionProfiles
import dev.youdroid.mobideck.protocol.WireProfileSummary
import java.nio.file.Path
import java.nio.file.Paths
import dev.youdroid.mobideck.desktop.server.editor.ProfileEditorService
import dev.youdroid.mobideck.desktop.server.discovery.DiscoveryStatus
import dev.youdroid.mobideck.desktop.server.input.InputInjector
import dev.youdroid.mobideck.desktop.server.pairing.PairingService
import dev.youdroid.mobideck.desktop.server.session.ConnectedDevice
import dev.youdroid.mobideck.desktop.server.session.DeckSessions
import dev.youdroid.mobideck.desktop.server.session.KeyFailure
import dev.youdroid.mobideck.desktop.server.session.ProtocolLimits
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.session.SessionEvents
import dev.youdroid.mobideck.desktop.server.storage.DeviceStore
import dev.youdroid.mobideck.desktop.server.storage.FileDeviceStore
import dev.youdroid.mobideck.desktop.server.storage.FileProfileStore
import dev.youdroid.mobideck.desktop.server.storage.FileServerIdentityStore
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.MachineSettings
import dev.youdroid.mobideck.desktop.server.storage.ProfileStore
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentityStore
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.desktop.server.storage.ensureDataDir
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.desktop.server.storage.loadSettings
import dev.youdroid.mobideck.desktop.server.storage.writePrivateFile
import dev.youdroid.mobideck.protocol.ServerFeatureNames
import dev.youdroid.mobideck.desktop.server.follow.FollowAppService
import dev.youdroid.mobideck.desktop.server.follow.FrontmostHub
import dev.youdroid.mobideck.desktop.server.images.ImageOutcome
import dev.youdroid.mobideck.desktop.server.strip.AppIcon
import dev.youdroid.mobideck.desktop.server.strip.StripApi
import dev.youdroid.mobideck.desktop.server.strip.StripListener
import dev.youdroid.mobideck.desktop.server.strip.StripService
import dev.youdroid.mobideck.protocol.ServerMessage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.net.BindException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The OS edges and policies a [DesktopCompanion] runs with. Tests pass fakes; `Main.kt` the real ones. */
class CompanionEdges(
    val commandBuilder: CommandBuilder,
    val actionRunner: ActionRunner,
    val discovery: Discovery,
    /** v1.4 remote input; null = `pointer` / `keyboard` are never advertised. */
    val inputInjector: InputInjector? = null,
    val actionValidator: ActionValidator = StructuralActionValidator,
    val platform: Platform = Platform.current(),
    val clock: Clock = SystemClock,
    val logger: ServerLogger = ServerLogger.SILENT,
    /** Emits when the input helper finds macOS Accessibility not granted (see [systemEdges]). */
    val accessibilityBlocked: Flow<Unit> = emptyFlow(),
    /**
     * The app macOS attributes our keystrokes to (Accessibility), or null. May walk the process tree,
     * so it is first called by [DesktopCompanion.start] on the IO dispatcher, never at construction
     * (D6); implementations cache it.
     */
    val responsibleApp: () -> String? = { null },
    /** Key pictures (files via `sips`, app icons); default: none, so tests never spawn a process. */
    val imageLoader: ImageLoader = ImageLoader.NONE,
    /** Phase 3 (KEYSTATE-LIVE): readers behind live keys; default none ("Not available"), no process spawned. */
    val liveSources: LiveSources = LiveSources.NONE,
    /** Phase 3 (STRIP-FOLLOW): volume / brightness sliders; default none. */
    val levelControl: LevelControl = NoLevelControl,
    /** Phase 3 (STRIP-FOLLOW): the frontmost-app watcher; null = unsupported (no app region, no follow). */
    val frontmostApp: FrontmostApp? = null,
    // Phase 4: each agent wires its own edge in `systemEdges` and the desktop app's factory.
    /** Phase 4 (CLIPBOARD, used by RELAY-ENDPOINT too): the OS clipboard; default none, so tests never touch the real one. */
    val clipboard: dev.youdroid.mobideck.desktop.server.clipboard.Clipboard = dev.youdroid.mobideck.desktop.server.clipboard.NoClipboard,
    /** Phase 4 (RELAY-ENDPOINT): the native file picker for `sendFiles`; null = headless (needs the MobiDeck app). */
    val filePicker: dev.youdroid.mobideck.desktop.server.files.FilePicker? = null,
    /** Phase 4 (RELAY-ENDPOINT): where received files land; null = receiving files is unsupported (tests pass `TempDownloadsFolder`). */
    val downloads: dev.youdroid.mobideck.desktop.server.files.DownloadsFolder? = null,
    /** Phase 4 (RELAY-ENDPOINT): "Show in Finder / Explorer"; null = not offered. */
    val reveal: dev.youdroid.mobideck.desktop.server.files.Reveal? = null,
    // Phase 5 (camera / OBS).
    /** Phase 5 (CAMERA-IO builds it in `systemEdges`, CAMERA-CORE uses it): extension link + MJPEG server; null = no `camera` feature (not macOS). */
    val camera: dev.youdroid.mobideck.desktop.server.camera.CameraEdges? = null,
)

/** The files in the data folder. Defaults: the real files in [ServerConfig.home]. */
class CompanionStores(
    val identity: ServerIdentityStore,
    val devices: DeviceStore,
    val settings: SettingsStore,
    val profile: ProfileStore,
    /** v1.4 decks: the data folder holding `profiles/<id>.json` ([profile] is its default deck); null = one deck. */
    val decksHome: Path? = null,
) {
    companion object {
        fun inHome(config: ServerConfig) = CompanionStores(
            identity = FileServerIdentityStore(config.home),
            devices = FileDeviceStore(config.home),
            settings = FileSettingsStore(config.home),
            profile = FileProfileStore.inHome(config.home),
            decksHome = config.home,
        )
    }
}

/**
 * The companion as a library: what the Electron app's `startCompanion` does (desktop-companion/src/
 * companion.ts), behind [CompanionApi] for the desktop UI and `Main.kt`.
 *
 * - [start]: data folder (0700), first-run `profile.json` from the bundled example, profile and
 *   settings, server identity, pairing, the WebSocket server, mDNS; `profile.json` (and
 *   `devices.json`, for revokes made elsewhere) are then re-read every [reloadIntervalMs]: a valid
 *   edit is pushed to phones, an invalid one is reported and the last good profile stays.
 * - Failures end in [status] (PortInUse, ConfigError, Failed), never as exceptions.
 */
class DesktopCompanion(
    private val config: ServerConfig,
    private val edges: CompanionEdges,
    private val stores: CompanionStores = CompanionStores.inHome(config),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val reloadIntervalMs: Long = DEFAULT_RELOAD_INTERVAL_MS,
    private val handshakeTimeoutMs: Long? = null,
    /** First-run profile.json text; default: the example profile bundled from desktop-companion/examples. */
    private val exampleProfile: () -> String = ::bundledExampleProfile,
    /** Where start / stop / revoke do their file, process and socket work: never the UI thread. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : CompanionApi {
    private val logger = edges.logger
    private val lifecycle = Mutex()

    private val mutableStatus = MutableStateFlow<ServerStatus>(ServerStatus.Stopped)
    override val status: StateFlow<ServerStatus> = mutableStatus.asStateFlow()

    private val mutablePairingCode = MutableStateFlow<String?>(null)
    override val pairingCode: StateFlow<String?> = mutablePairingCode.asStateFlow()

    private val mutablePairedDevices = MutableStateFlow<List<PairedDevice>>(emptyList())
    override val pairedDevices: StateFlow<List<PairedDevice>> = mutablePairedDevices.asStateFlow()

    override val discovery: StateFlow<DiscoveryStatus> = edges.discovery.status

    private val mutableKeyFailures = MutableSharedFlow<KeyFailure>(extraBufferCapacity = EVENT_BUFFER)

    /** Keys whose action failed (e.g. macOS Accessibility not granted), for the window. */
    val keyFailures: SharedFlow<KeyFailure> = mutableKeyFailures.asSharedFlow()

    private val mutableConfigErrors = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = EVENT_BUFFER)

    /** An edit to profile.json was invalid (the last good profile stays), or settings.json was. */
    val configErrors: SharedFlow<String> = mutableConfigErrors.asSharedFlow()

    private val mutableConfigWarning = MutableStateFlow<String?>(null)
    override val configWarning: StateFlow<String?> = mutableConfigWarning.asStateFlow()

    private val mutableRecentFailures = MutableStateFlow<List<KeyFailureNotice>>(emptyList())
    override val recentFailures: StateFlow<List<KeyFailureNotice>> = mutableRecentFailures.asStateFlow()

    private val mutableAccessibilityBlocked = MutableStateFlow(false)
    override val accessibilityBlocked: StateFlow<Boolean> = mutableAccessibilityBlocked.asStateFlow()

    private val reloadRequests = Channel<Unit>(Channel.CONFLATED)

    /**
     * The deck editor over the active deck. A save triggers [requestProfileReload], so phones get the
     * new deck at once instead of at the next poll.
     */
    val editor: DeckEditorApi by lazy {
        ProfileEditorService(
            activeProfile = ::activeStore,
            validator = edges.actionValidator,
            platform = edges.platform,
            onWritten = ::requestProfileReload,
            io = io,
            activeDeckId = ::activeDeckId,
        )
    }

    /**
     * settings.json as this companion reads and writes it (`activeProfile`). The window's settings
     * must write through this same instance: it is the lock (`exclusively`) both writers share.
     */
    val settingsStore: SettingsStore get() = stores.settings

    /** Re-reads profile.json now (hot reload) instead of at the next poll. No-op while stopped. */
    fun requestProfileReload() {
        reloadRequests.trySend(Unit)
    }

    // ---- v1.4 decks and key images (PROFILES-IMAGES) ----

    private val library: DeckLibrary? = stores.decksHome?.let { DeckLibrary(it, edges.actionValidator) }
    private val activeDeck = SettingsActiveDeck(stores.settings)
    private val switcher: DeckSwitcher? = library?.let { DeckSwitcher(it, SwitchMarkingSetting(), ::activateDeck) }

    init {
        switcher?.subscribe { running?.sessions?.profilesChanged() }
    }

    private val imageContext = SourceContext(edges.platform, config.home, Paths.get(System.getProperty("user.home")))
    private val imageResolver = ImageResolver(edges.imageLoader, imageContext, logger, io = io)

    /** Key pictures for the window (same conversion and cache as the ones phones get). */
    val images: ImagesApi by lazy { DiskImagesApi(imageResolver, imageContext, io) }

    /** The decks on this computer (Settings › Decks); a single deck when there is no decks folder. */
    val profiles: ProfilesApi by lazy {
        val decks = library
        val active = switcher
        if (decks == null || active == null) {
            SingleDeckProfiles()
        } else {
            DeckManager(decks, active, { spec -> loadDeckImage(spec) }, edges.actionValidator, edges.clock, io)
        }
    }

    /** The ACTIVE deck's file. */
    private fun activeStore(): ProfileStore = storeOf(activeDeckId())

    /** Deck [id]'s file (profile.json for the default deck, else profiles/<id>.json). */
    private fun storeOf(id: String): ProfileStore {
        if (id == DEFAULT_PROFILE_ID) return stores.profile
        return library?.storeFor(id) ?: stores.profile
    }

    private fun activeDeckId(): String = switcher?.activeId() ?: DEFAULT_PROFILE_ID

    /** The deck [activateDeck] last published: any other change of the active id happened outside a switch. */
    @Volatile private var activatedId: String? = null

    /**
     * settings.json `activeProfile` for the switcher, marking a switch as ours BEFORE the id changes.
     * The switcher persists the id and only then calls [activateDeck]; without the mark, a watcher tick
     * in between would take the new id for an outside fallback and publish the deck a second time.
     */
    private inner class SwitchMarkingSetting : ActiveDeckSetting {
        override fun get(): String? = activeDeck.get()

        override fun set(id: String?) {
            val previous = activatedId
            activatedId = id ?: DEFAULT_PROFILE_ID
            var saved = false
            try {
                activeDeck.set(id)
                saved = true
            } finally {
                if (!saved) activatedId = previous
            }
        }
    }

    /** A switch (window or phone): publish the deck, then the editor shows it; the watcher follows on its own. */
    private suspend fun activateDeck(id: String, config: ProfileConfig) {
        activatedId = id
        logger.info("Switched to deck \"${config.name}\" ($id).")
        running?.publisher?.publish(config)
        editor.reload()
        requestProfileReload()
    }

    /** export.ts `loadImage`: an image path as written in a deck → PNG bytes. */
    private suspend fun loadDeckImage(spec: String): ByteArray =
        edges.imageLoader.load(ImageSource.File(resolveUserPath(spec, imageContext.profileDir, imageContext.homeDir).toString()))

    private fun sessionProfiles(decks: DeckSwitcher) = object : SessionProfiles {
        override fun activeId(): String = decks.activeId()

        override fun list(): List<WireProfileSummary> = decks.list()

        override suspend fun select(id: String): SessionProfiles.Outcome = when (val outcome = decks.select(id)) {
            SelectOutcome.Ok -> SessionProfiles.Outcome.Ok
            is SelectOutcome.Failed -> SessionProfiles.Outcome.Failed(outcome.code == SelectOutcome.Code.UnknownProfile, outcome.message)
        }
    }

    /**
     * The deck phones see at start: the persisted active deck, else profile.json (also when the
     * active deck is gone or broken, as the reference does). Returns its document and config.
     */
    private fun startDeck(defaultDocument: JsonDocument, defaultConfig: ProfileConfig): Pair<JsonDocument, ProfileConfig> {
        val decks = library ?: return defaultDocument to defaultConfig
        switcher?.prime()
        val persisted = activeDeck.get()
        val id = activeDeckId()
        if (id == DEFAULT_PROFILE_ID) {
            if (persisted != null && persisted != DEFAULT_PROFILE_ID) logger.warn("The active deck \"$persisted\" no longer exists; showing profile.json.")
            return defaultDocument to defaultConfig
        }
        val document = decks.storeFor(id)?.read() ?: JsonDocument.Missing
        val loaded = validateProfile(document)
        if (loaded is ConfigResult.Ok) return document to loaded.config
        logger.error("The active deck \"$id\" is invalid; showing profile.json instead.")
        activeDeck.forgetForThisRun()
        return defaultDocument to defaultConfig
    }

    private class Running(
        val server: DeckServer,
        val sessions: DeckSessions,
        val pairing: PairingService,
        val jobs: List<Job>,
        val publisher: LayoutPublisher,
    )

    @Volatile private var running: Running? = null

    /** The profile phones currently get, or null while stopped. */
    val currentProfile: ProfileConfig? get() = running?.sessions?.config

    override suspend fun start() = withContext(io) { lifecycle.withLock { startUnderLock() } }

    private suspend fun startUnderLock() {
        if (running != null) return
        mutableStatus.value = ServerStatus.Starting
        val status = try {
            startLocked()
        } catch (e: CancellationException) {
            undoPartialStart()
            throw e
        } catch (e: Exception) {
            logger.error("Could not start: ${e.message}")
            ServerStatus.Failed(e.message ?: e.toString())
        }
        if (status !is ServerStatus.Running) undoPartialStart()
        mutableStatus.value = status
    }

    /**
     * A start that ended before [running] was set (port taken, invalid profile, a throw): the live
     * keys and the strip / follow wiring it already set up are released, so they do not keep feeding
     * a [DeckSessions] no server will ever use.
     */
    private fun undoPartialStart() {
        if (running != null) return
        stopStripFollow()
        stopLiveKeys()
        // CAMERA-CORE: the sessions' camera-demand watcher and the never-started camera service.
        partialSessions?.closeAll()
        partialSessions = null
        cameraRun?.let { it.service.close() }
        cameraRun = null
    }

    /** The [DeckSessions] of a start in progress, until [running] owns it (so a failed start can close it). */
    private var partialSessions: DeckSessions? = null

    /** Tests: whether a camera service (and its link) is held for a server run. */
    internal val holdsCameraForTests: Boolean get() = cameraRun != null

    private suspend fun startLocked(): ServerStatus {
        ensureDataDir(config.home)
        // D6: the process walk runs here (IO dispatcher), not before the window opens.
        edges.responsibleApp()
        mutableConfigWarning.value = null
        val defaultDocument = readProfile(createIfMissing = true)
        val defaultProfile = when (val loaded = validateProfile(defaultDocument)) {
            is ConfigResult.Ok -> loaded.config
            is ConfigResult.Invalid -> return ServerStatus.ConfigError("profile.json is invalid:\n${formatErrors(loaded.errors)}")
        }
        val (profileDocument, profile) = startDeck(defaultDocument, defaultProfile)
        val settings = loadSettings(stores.settings).let { loaded ->
            if (loaded.errors.isNotEmpty()) {
                reportConfigProblem("settings.json is invalid; using defaults (clipboard history and remote input off):\n${formatErrors(loaded.errors)}")
            }
            loaded.settings
        }
        val identity = stores.identity.load()
        val pairing = PairingService(stores.devices, edges.clock)
        val sessions = DeckSessions(
            identity = identity,
            pairing = pairing,
            config = profile,
            execution = ActionExecution(edges.commandBuilder, edges.actionRunner, edges.platform, clipboard = clipboardHistory),
            platform = edges.platform,
            clock = edges.clock,
            logger = logger,
            events = object : SessionEvents {
                override fun devicePaired(device: ConnectedDevice) = refreshDevices()

                override fun keyFailed(failure: KeyFailure) {
                    mutableKeyFailures.tryEmit(failure)
                    val notice = KeyFailureNotice(failure.keyId, failure.message, edges.clock.nowMillis(), failure.accessibilityBlocked)
                    mutableRecentFailures.update { (listOf(notice) + it).take(CompanionApi.MAX_RECENT_FAILURES) }
                    if (failure.accessibilityBlocked) accessibilityBlockedNow()
                }
            },
            remoteInput = edges.inputInjector,
            features = featuresFor(settings),
            handshakeTimeoutMs = handshakeTimeoutMs ?: ProtocolLimits.HANDSHAKE_TIMEOUT_MS,
            profiles = switcher?.let(::sessionProfiles),
            // Phase 3: each agent adds its arguments only under its own marker.
            // -- KEYSTATE-LIVE --
            keyStates = newLiveKeys().hub,
            liveKeys = liveKeysOrNone(),

            // -- STRIP-FOLLOW --
            strip = stripService,
            follow = follow,

            // -- REMOTE-INPUT --

            // -- SECURITY --

            // Phase 4: each agent adds its arguments only under its own marker.
            // -- RELAY-ENDPOINT --
            relay = relayFor(identity),

            // -- CLIPBOARD --
            clipboardHistory = newClipboardHistory(),

            // Phase 5: each agent adds its arguments only under its own marker.
            // -- CAMERA-CORE --
            camera = newCameraService(),

        )
        partialSessions = sessions
        // Key images: the layout waits at most LayoutPublisher.IMAGE_WAIT_MS for them, then follows.
        startStripFollow(sessions)
        val publisher = LayoutPublisher(imageResolver::resolve, sessions::updateDeck, scope, logger)
        publisher.publish(profile)
        applyRemoteInput(settings.remoteInput)
        val server = DeckServer(config, sessions)
        try {
            server.start()
        } catch (_: BindException) {
            return ServerStatus.PortInUse(config.port)
        }
        val port = server.boundPort ?: config.port
        // The code is there when start returns (the collector below follows later rotations).
        mutablePairingCode.value = pairing.code
        val jobs = listOf(
            scope.launch { pairing.codes.collect { mutablePairingCode.value = it } },
            scope.launch { pairing.pausedUntilMillis.collect { mutablePairingPausedUntil.value = it } },
            scope.launch { sessions.connectedDevices.collect { refreshDevices(it) } },
            scope.launch { watchFiles(sessions, publisher, profileDocument, profile) },
            // Subscribed before start returns, so a block reported right away is not lost.
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { edges.accessibilityBlocked.collect { accessibilityBlockedNow() } },
        )
        running = Running(server, sessions, pairing, jobs, publisher)
        partialSessions = null
        startCamera() // CAMERA-CORE: the extension link and the OBS stream, once the server is up (companion.ts)
        refreshDevices()
        try {
            edges.discovery.advertise(identity, port)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Discovery reports its own failures in its status; phones can still connect by IP / QR.
            logger.warn("mDNS advertising failed (${e.message}); phones can still connect by IP.")
        }
        logger.info("MobiDeck companion \"${identity.serverName}\" listening on port $port")
        return ServerStatus.Running(port, identity.serverId, identity.serverName)
    }

    override suspend fun stop() = withContext(io) { lifecycle.withLock { stopUnderLock() } }

    private suspend fun stopUnderLock() {
        val current = running ?: return
        running = null
        current.jobs.forEach { it.cancel() }
        stopStripFollow()
        current.sessions.closeAll()
        stopCamera() // CAMERA-CORE: the card goes away, the OBS stream and the extension link close
        relayEndpoint.close() // RELAY-ENDPOINT: running transfers end with the server, as the reference's do
        stopClipboardHistory() // CLIPBOARD: items forgotten, previews cleared (before the hub closes)
        stopLiveKeys() // KEYSTATE-LIVE: readers stop, overrides are dropped with the hub
        try {
            edges.discovery.stop()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Stopping mDNS failed: ${e.message}")
        }
        current.server.stop()
        // Like the reference's stop (companion.ts): the helper process ends with the server; the
        // next start launches a fresh one on the first input.
        edges.inputInjector?.close()
        mutablePairingCode.value = null
        mutablePairingPausedUntil.value = null
        mutableStatus.value = ServerStatus.Stopped
        refreshDevices(emptyList())
    }

    /**
     * Re-reads settings.json and applies it to the running server, as the reference's `setSettings`
     * (companion.ts): the pointer speed, `pointer` / `keyboard` advertised (phones are told at once)
     * and, when remote input is switched off, held buttons released and the input helper closed (a
     * fresh one starts when it is switched on again). No-op while stopped: [start] reads the file.
     */
    suspend fun applySettings() = withContext(io) {
        lifecycle.withLock {
            val current = running ?: return@withLock
            val loaded = loadSettings(stores.settings)
            if (loaded.errors.isNotEmpty()) {
                reportConfigProblem("settings.json is invalid; using defaults (clipboard history and remote input off):\n${formatErrors(loaded.errors)}")
            }
            val remoteInput = loaded.settings.remoteInput
            // The injector first: input still queued for a phone is refused from here on.
            applyRemoteInput(remoteInput)
            current.sessions.setFeatures(featuresFor(loaded.settings))
            logger.info("Remote input ${if (remoteInput.enabled) "enabled" else "disabled"} (pointer speed ${remoteInput.pointerSpeed})")
        }
    }

    override fun rotatePairingCode() {
        running?.pairing?.startOver()
    }

    override suspend fun revoke(deviceId: String): Boolean = withContext(io) { revokeNow(deviceId) }

    private fun revokeNow(deviceId: String): Boolean {
        val current = running
        val removed = current?.pairing?.revoke(deviceId) ?: stores.devices.remove(deviceId)
        current?.sessions?.disconnectDevice(deviceId)
        if (removed) logger.info("Revoked $deviceId")
        refreshDevices()
        return removed
    }

    // ---------------------------------------------------------------------------------------------

    private fun featuresFor(settings: MachineSettings): List<String> = buildList {
        addAll(DeckSessions.DEFAULT_FEATURES)
        if (edges.camera != null) add(ServerFeatureNames.CAMERA) // CAMERA-CORE: macOS only (server.ts defaultFeatures), before relay
        add(ServerFeatureNames.RELAY) // RELAY-ENDPOINT: always on (server.ts defaultFeatures), before pointer / keyboard
        if (settings.remoteInput.enabled && edges.inputInjector != null) {
            add(ServerFeatureNames.POINTER)
            add(ServerFeatureNames.KEYBOARD)
        }
    }

    private fun reportConfigProblem(message: String) {
        logger.error(message)
        mutableConfigWarning.value = message
        mutableConfigErrors.tryEmit(message)
    }

    private fun readProfile(createIfMissing: Boolean): JsonDocument {
        val document = stores.profile.read()
        if (document != JsonDocument.Missing || !createIfMissing) return document
        writeExampleProfile()
        return stores.profile.read()
    }

    private fun validateProfile(document: JsonDocument): ConfigResult =
        when (document) {
            JsonDocument.Missing -> ConfigResult.Invalid(listOf(ValidationError("$", "profile.json does not exist")))
            is JsonDocument.Invalid -> ConfigResult.Invalid(listOf(ValidationError("$", document.reason)))
            is JsonDocument.Present -> validateProfileConfig(document.json, edges.actionValidator)
        }

    /** First run: the example deck, byte for byte (the file the user then edits). */
    private fun writeExampleProfile() {
        val path = config.home.resolve(FileProfileStore.FILE_NAME)
        if (stores.profile is FileProfileStore) {
            writePrivateFile(path, exampleProfile())
        } else {
            stores.profile.write(Json.parseToJsonElement(exampleProfile()) as JsonObject)
        }
        logger.info("Created $path from the example profile. Edit it to change your keys; changes reload live.")
    }

    /**
     * Polls profile.json (hot reload, keeping the last good one) and devices.json (revokes elsewhere).
     * Starts from the document [start] loaded, so an edit saved while starting is still picked up.
     */
    private suspend fun watchFiles(sessions: DeckSessions, publisher: LayoutPublisher, initialDocument: JsonDocument, initial: ProfileConfig) {
        var watchedId = activeDeckId()
        var lastProfile: JsonDocument = initialDocument
        // A corrupt devices.json must not end the watcher: it retries every tick.
        var lastDevices = runCatching { stores.devices.list() }.getOrNull()
        var lastGood = initial
        while (scope.isActive) {
            withTimeoutOrNull(reloadIntervalMs) { reloadRequests.receive() }
            // The id first, then that deck's file: reading the file of the active deck and then the id
            // could pair one deck's document with another's id when a switch lands in between.
            val id = activeDeckId()
            val document = storeOf(id).read()
            if (id != watchedId) {
                // A switch through activateDeck already published the deck. Otherwise the active deck's
                // file was deleted or renamed outside the app and the id fell back: publish what phones
                // must now see, and tell them the list changed.
                val switched = id == activatedId
                watchedId = id
                lastProfile = document
                val loaded = (validateProfile(document) as? ConfigResult.Ok)?.config
                loaded?.let { lastGood = it }
                if (!switched) {
                    activatedId = id
                    loaded?.let {
                        logger.warn("The active deck's file is gone; showing \"${it.name}\" ($id).")
                        publisher.publish(it)
                    }
                    switcher?.changed()
                }
                // The editor follows whatever is active now (a no-op after activateDeck's own reload).
                editor.reload()
            } else if (document != lastProfile && document !is JsonDocument.Missing) {
                lastProfile = document
                when (val result = validateProfile(document)) {
                    is ConfigResult.Ok -> {
                        // As the reference's configReloaded: a usable profile clears the warning.
                        mutableConfigWarning.value = null
                        if (result.config != lastGood) {
                            lastGood = result.config
                            logger.info("Reloaded profile.json")
                            publisher.publish(result.config)
                        }
                        // A hand edit may have renamed the deck.
                        switcher?.changed()
                    }
                    is ConfigResult.Invalid ->
                        reportConfigProblem("Ignoring invalid edit to profile.json (keeping the last good profile):\n${formatErrors(result.errors)}")
                }
                // As the reference's notifyDeckChanged: the editor shows the file as it is now (a hand
                // edit, a rename in Settings › Decks, an invalid edit's errors), so the next change is
                // made against it instead of ending in a conflict. A no-op after the editor's own save.
                editor.reload()
            }
            val devices = runCatching { stores.devices.list() }.getOrNull() ?: continue
            // A device revoked by another process: drop its connections now, not at its next press.
            val paired = devices.map { it.deviceId }.toSet()
            sessions.connectedDevices.value.map { it.deviceId }.filter { it !in paired }.distinct().forEach(sessions::disconnectDevice)
            if (devices != lastDevices) {
                lastDevices = devices
                refreshDevices()
            }
        }
    }

    private fun refreshDevices(connected: List<ConnectedDevice> = running?.sessions?.connectedDevices?.value.orEmpty()) {
        val online = connected.map { it.deviceId }.toSet()
        val devices = runCatching { stores.devices.list() }.getOrElse {
            logger.error("Cannot read devices.json: ${it.message}")
            return
        }
        mutablePairedDevices.value = devices
            .map { PairedDevice(it.deviceId, it.deviceName, it.pairedAt, it.lastSeenAt, connected = it.deviceId in online) }
            .sortedByDescending { it.pairedAt }
    }

    // ---- Phase 3: each agent adds its members only in its own region below. ----

    // region KEYSTATE-LIVE

    /** The key-state hub and live-key service of one run of the server. */
    private class LiveKeys(val hub: KeyStateHub, val service: LiveKeyService) {
        fun close() {
            service.close()
            hub.close()
        }
    }

    @Volatile private var liveKeys: LiveKeys? = null

    /**
     * A fresh hub and service for the server being started (any earlier ones closed). Readers run only
     * while a phone is connected and only for the live / toggle keys of the deck phones get; custom
     * toggles run through the same builder and runner as key actions (a dry run only logs them).
     */
    private fun newLiveKeys(): LiveKeys {
        stopLiveKeys()
        val timer = CoroutineLiveTimer(scope)
        val hub = CoalescingKeyStateHub(timer, edges.clock::nowMillis)
        val execution = ActionExecution(edges.commandBuilder, edges.actionRunner, edges.platform, clipboard = clipboardHistory)
        val service = DefaultLiveKeyService(
            hub = hub,
            sources = edges.liveSources,
            timer = timer,
            scope = scope,
            runAction = { action -> execution.run(action).toPressOutcome() },
            logger = logger,
        )
        return LiveKeys(hub, service).also { liveKeys = it }
    }

    private fun liveKeysOrNone(): LiveKeyService = liveKeys?.service ?: NoLiveKeys

    private fun stopLiveKeys() {
        liveKeys?.close()
        liveKeys = null
    }

    private fun RunOutcome.toPressOutcome(): PressOutcome = when (this) {
        is RunOutcome.Unavailable -> PressOutcome(ok = false, message = message)
        is RunOutcome.Ran -> PressOutcome(ok, message)
        is RunOutcome.Threw -> PressOutcome(ok = false, message = ActionExecution.ACTION_FAILED)
    }

    // endregion

    // region STRIP-FOLLOW

    /** One frontmost-app helper for both the strip and follow-the-app (follow/shared-frontmost.ts). */
    private val frontmostHub = FrontmostHub(edges.frontmostApp)

    private val stripService: StripService by lazy {
        StripService(edges.platform, edges.levelControl, frontmostHub.subscriber(), ::loadAppIcon, scope, edges.clock, logger)
    }

    private val follow: FollowAppService by lazy { FollowAppService(frontmostHub.subscriber()) }

    /** Tests: phone-side strip / follow listeners and whether a live-key service is open. */
    internal val wiringForTests: Triple<Int, Int, Boolean>
        get() = Triple(stripService.listenerCount, follow.listenerCount, liveKeys != null)

    /** The Touch strip for the window's preview; its settings are edited through [editor]. */
    val strip: StripApi get() = stripService

    /** Subscriptions and the phones-connected watcher of the running server. */
    @Volatile private var stripFollowWiring: List<AutoCloseable> = emptyList()

    /** Strip changes, slider values and `showPage` hints go to phones; the watchers run while one is connected. */
    private fun startStripFollow(sessions: DeckSessions) {
        stripFollowWiring.forEach(AutoCloseable::close) // never two sets of wiring
        val toPhones = stripService.subscribe(object : StripListener {
            override fun strip(message: ServerMessage.Strip) = sessions.sendToPhones(message)

            override fun sliderValue(id: String, value: Double) = sessions.sendToPhones(ServerMessage.SliderValue(id, value.toFloat()))
        })
        val hints = follow.subscribe(sessions::sendToPhones)
        val holder = scope.launch {
            sessions.connectedDevices.map { it.isNotEmpty() }.distinctUntilChanged().collect { connected ->
                stripService.hold(StripService.HOLD_PHONES, connected)
                follow.hold(StripService.HOLD_PHONES, connected)
            }
        }
        stripFollowWiring = listOf(toPhones, hints, AutoCloseable { holder.cancel() })
    }

    private fun stopStripFollow() {
        stripFollowWiring.forEach(AutoCloseable::close)
        stripFollowWiring = emptyList()
        stripService.hold(StripService.HOLD_PHONES, false)
        follow.hold(StripService.HOLD_PHONES, false)
    }

    /** The frontmost app's icon for `strip.app.image`, converted and cached like key pictures. */
    private suspend fun loadAppIcon(path: String): AppIcon? =
        (imageResolver.load(ImageSource.App(path)) as? ImageOutcome.Ok)?.image?.let { AppIcon(it.hash, it.bytes) }

    // endregion

    // region REMOTE-INPUT

    private val mutableAccessibilityBlocks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    /**
     * Every time macOS refused our input or keystrokes (the helper throttles it to one per
     * `FAILURE_REPORT_INTERVAL_MS`). The window re-checks the Accessibility grant on each, as the
     * reference's `accessibilityBlocked: () => publish()` does (main.ts), so its banners follow a
     * grant that was switched off again.
     */
    val accessibilityBlocks: SharedFlow<Unit> = mutableAccessibilityBlocks.asSharedFlow()

    private fun accessibilityBlockedNow() {
        mutableAccessibilityBlocked.value = true
        mutableAccessibilityBlocks.tryEmit(Unit)
    }

    /** settings.json `remoteInput` → the injector (service.ts `setSettings`): speed, then the on/off switch. */
    private fun applyRemoteInput(settings: dev.youdroid.mobideck.desktop.server.storage.RemoteInputSettings) {
        val input = edges.inputInjector ?: return
        input.setPointerSpeed(settings.pointerSpeed)
        input.setEnabled(settings.enabled)
    }

    // endregion

    // region SECURITY

    private val mutablePairingPausedUntil = MutableStateFlow<Long?>(null)

    override val pairingPausedUntil: StateFlow<Long?> = mutablePairingPausedUntil.asStateFlow()

    // endregion

    // ---- Phase 4: each agent adds its members only in its own region below. ----

    // region RELAY-ENDPOINT

    /**
     * v1.6 clipboard and files between computers, through the phone (relay/RelayEndpoint.kt). One for
     * the companion's lifetime, so the window keeps it across restarts; received files land in
     * [CompanionEdges.downloads], else `<data folder>/downloads` (as the reference CLI does).
     */
    private val relayEndpoint: dev.youdroid.mobideck.desktop.server.relay.RelayEndpoint by lazy {
        dev.youdroid.mobideck.desktop.server.relay.RelayEndpoint(
            platform = edges.platform,
            settingsStore = stores.settings,
            downloads = edges.downloads ?: dev.youdroid.mobideck.desktop.server.files.DataFolderDownloads(config.home),
            clipboard = edges.clipboard,
            filePicker = edges.filePicker,
            revealer = edges.reveal,
            logger = logger,
            clock = edges.clock,
            scope = scope,
            io = io,
        )
    }

    /** Peers, transfers and the receive switches for the window (Transfers screen). */
    val relay: dev.youdroid.mobideck.desktop.server.relay.RelayApi get() = relayEndpoint

    /** The endpoint for a server being started: this computer's id, then the 24 h cleanup of partial data. */
    private fun relayFor(identity: dev.youdroid.mobideck.desktop.server.storage.ServerIdentity): dev.youdroid.mobideck.desktop.server.relay.RelaySessions =
        relayEndpoint.also { it.open(identity.serverId) }

    // endregion

    // region CLIPBOARD

    /**
     * The v1.4 clipboard history for the window and press-time `pasteClip` / `{clipboard}` (D4): the
     * switch in settings.json (written through [settingsStore], the lock every writer shares), the
     * items in memory only. Lives as long as the companion; each run of the server polls it through
     * its own [ClipboardHistoryService].
     */
    val clipboardHistory: dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryStore by lazy {
        dev.youdroid.mobideck.desktop.server.clipboard.SettingsClipboardHistoryStore(stores.settings, edges.clipboard, io)
    }

    @Volatile private var clipboardService: dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryService? = null

    /**
     * Reads the switch and starts the polling service of the server being started (any earlier one
     * closed), over the run's key-state hub. A clipboard the history may not poll (`NoClipboard`, or
     * no native reader on this platform): never polls.
     */
    private suspend fun newClipboardHistory(): dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryService? {
        stopClipboardHistory()
        clipboardHistory.load()
        val hub = liveKeys?.hub ?: return null
        val reader = edges.clipboard.takeIf { it.canPollHistory }
        return dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryService(clipboardHistory, reader, hub, scope)
            .also { clipboardService = it }
    }

    private fun stopClipboardHistory() {
        clipboardService?.close()
        clipboardService = null
    }

    // endregion

    // ---- Phase 5: each agent adds its members only in its own region below. ----

    // region CAMERA-CORE

    private val companionWebcam = dev.youdroid.mobideck.desktop.server.camera.CompanionWebcam()

    /**
     * v1.5 webcam for the window (Status card, "MobiDeck Webcam" window): the running server's camera
     * service; [NoWebcamApi][dev.youdroid.mobideck.desktop.server.camera.NoWebcamApi] without
     * [CompanionEdges.camera] (not macOS). Its status is null while the server is stopped.
     */
    val webcam: dev.youdroid.mobideck.desktop.server.camera.WebcamApi =
        if (edges.camera != null) companionWebcam else dev.youdroid.mobideck.desktop.server.camera.NoWebcamApi

    /** One camera run per server run (companion.ts): the service over a not-yet-started link, then the OBS stream. */
    private class CameraRun(
        val service: dev.youdroid.mobideck.desktop.server.camera.CameraService,
        val link: dev.youdroid.mobideck.desktop.server.camera.CameraExtensionLink,
    ) {
        var mjpeg: dev.youdroid.mobideck.desktop.server.camera.MjpegServer? = null
    }

    @Volatile private var cameraRun: CameraRun? = null

    /** A fresh service for the server being started (any earlier, never-started one closed); null = no camera. */
    private fun newCameraService(): dev.youdroid.mobideck.desktop.server.camera.CameraService? {
        cameraRun?.service?.close() // a start that failed before startCamera
        cameraRun = null
        val camera = edges.camera ?: return null
        val link = camera.extensionLink(camera.ports.extension)
        val service = dev.youdroid.mobideck.desktop.server.camera.DefaultCameraService(link, edges.clock)
        cameraRun = CameraRun(service, link)
        return service
    }

    /** The server is up: connect to the extension, start the OBS stream (a failure only costs that route), show the card. */
    private suspend fun startCamera() {
        val run = cameraRun ?: return
        val camera = edges.camera ?: return
        run.link.start()
        camera.mjpeg?.let { starter ->
            try {
                run.mjpeg = starter.start(run.service, camera.ports.mjpeg).also { run.service.setStreamUrl(it.pageUrl) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: BindException) {
                logger.warn("Webcam: port ${camera.ports.mjpeg} is already in use; the local stream for OBS is off.")
            } catch (e: Exception) {
                logger.warn("Webcam: the local stream for OBS is off (${e.message}).")
            }
        }
        companionWebcam.attach(run.service)
    }

    private suspend fun stopCamera() {
        val run = cameraRun ?: return
        cameraRun = null
        companionWebcam.detach()
        try {
            run.mjpeg?.close()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Webcam: closing the local stream failed: ${e.message}")
        }
        run.service.close()
    }

    // endregion

    companion object {
        const val DEFAULT_RELOAD_INTERVAL_MS = 1_000L
        private const val EVENT_BUFFER = 16
        private const val EXAMPLE_PROFILE_RESOURCE = "/dev/youdroid/mobideck/desktop/server/deck/profile.example.json"

        /** desktop-companion/examples/profile.example.json, copied into the jar at build time. */
        fun bundledExampleProfile(): String =
            DesktopCompanion::class.java.getResource(EXAMPLE_PROFILE_RESOURCE)?.readText()
                ?: error("example profile missing from the build ($EXAMPLE_PROFILE_RESOURCE)")
    }
}
