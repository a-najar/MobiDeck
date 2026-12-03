package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import kotlinx.serialization.json.JsonObject

// The action picker's data: a fixed catalogue of user-level actions ("Play/Pause", "Lock screen",
// "Keyboard shortcut…") and the ONLY place a key's action is built from what the window picked.
// Reference: desktop-companion/src/action-catalog.ts (types and views) and src/multi-step.ts (the
// multi-step editor's steps). The full port is [ReferenceActionCatalog]; [StarterActionCatalog] is
// a small stand-in kept for tests that only need a few entries.

enum class ActionCategoryId(val title: String) {
    Media("Media"),
    Sound("Sound"),
    System("System"),
    Custom("Custom"),
    Advanced("Advanced"),
    Live("Live & toggles"),
    Meeting("Meetings"),
    Clipboard("Clipboard & snippets"),
    Relay("Other computers"),
}

/** Which form the picker shows before adding (every form also has a label field). */
enum class ActionForm { None, Media, Shortcut, Text, Url, Path, Shell, Snippet, Clip, Peer }

/** What the picker may send with an entry id. Every field is optional and checked per entry. */
data class ActionParams(
    val label: String? = null,
    /** Recorded shortcut as hotkey key names (`["cmd", "shift", "4"]`). */
    val keys: List<String>? = null,
    val text: String? = null,
    val url: String? = null,
    /** A path the app itself got from its own file dialog (see [CatalogContext.findPickedPath]). */
    val path: String? = null,
    val command: String? = null,
    /** macOS media player (one of [ActionCatalogView.players]); null = whatever is playing. */
    val player: String? = null,
    /** v1.4: id of a snippet of the profile's library. */
    val snippet: String? = null,
    /** v1.4: which recent clipboard item to paste, 1-based. */
    val clip: String? = null,
    /** v1.6: target computer (a serverId of the current peers), or "other". */
    val peer: String? = null,
)

data class PickedPath(val path: String, val isDirectory: Boolean)

data class Peer(val id: String, val name: String)

/** What a build may look at besides the params. */
interface CatalogContext {
    val platform: Platform

    /** Only paths the app got from its own file dialog (short-lived allow-list); else null. */
    fun findPickedPath(path: String): PickedPath? = null

    /** v1.6: the other computers the phone is connected to right now. */
    fun peers(): List<Peer> = emptyList()

    /** Allow-list for "open app" steps: only apps of the app's own installed-apps scan; else null. */
    fun findApp(path: String): InstalledApp? = null
}

sealed interface CatalogBuild {
    data class Built(val key: NewKey) : CatalogBuild

    /** User-facing reason (unknown entry, other platform only, bad parameter…). */
    data class Refused(val message: String) : CatalogBuild
}

data class ActionEntryView(
    val id: String,
    val name: String,
    /** A v1.3 icon name (`deckSymbol(icon)` on the UI side). */
    val icon: String,
    val defaultLabel: String,
    val form: ActionForm,
    val hint: String? = null,
    val available: Boolean,
)

data class ActionCategoryView(val id: ActionCategoryId, val entries: List<ActionEntryView>) {
    val name: String get() = id.title
}

data class ActionInputLimits(val label: Int, val text: Int, val url: Int, val command: Int)

data class MultiStepLimits(val maxSteps: Int, val maxDelayMs: Int, val maxStepDelayMs: Int, val maxTotalDelayMs: Int, val defaultDelayMs: Int)

data class ActionCatalogView(
    val platform: Platform,
    val categories: List<ActionCategoryView>,
    val players: List<String>,
    val limits: ActionInputLimits,
    val multiStep: MultiStepLimits,
)

/** What the editor shows for one action (never the action itself). Reference: multi-step.ts `ActionSummary`. */
data class ActionSummary(val title: String, val detail: String? = null, val icon: String? = null)

/** One step as the multi-step editor shows it. */
sealed interface StepView {
    data class Action(val summary: ActionSummary) : StepView

    data class Delay(val ms: Int) : StepView
}

/** A key's gesture as the multi-step editor loads it. Reference: multi-step.ts `KeyStepsView`. */
data class KeyStepsView(val keyId: String, val gesture: KeyGesture, val label: String, val delayMs: Int, val steps: List<StepView>)

/** One step the multi-step editor sends back. Reference: multi-step.ts `StepRequest`. */
sealed interface StepRequest {
    /** Keep the key's existing step at [index] unchanged (it may be one the catalogue cannot build). */
    data class Keep(val index: Int) : StepRequest

    data class Entry(val entryId: String, val params: ActionParams) : StepRequest

    data class App(val appPath: String) : StepRequest

    data class Delay(val ms: Int) : StepRequest
}

sealed interface StepsBuild {
    /** One step → that plain action; several → a `multi` action. */
    data class Built(val action: JsonObject) : StepsBuild

    data class Refused(val message: String) : StepsBuild
}

/** A new step described before saving (multi-step.ts `describeStep`). */
sealed interface StepDescription {
    data class Described(val step: StepView) : StepDescription

    data class Refused(val message: String) : StepDescription
}

sealed interface KeyStepsResult {
    data class Loaded(val view: KeyStepsView) : KeyStepsResult

    data class Refused(val message: String) : KeyStepsResult
}

/**
 * The catalogue port. Pure (no I/O): the picker shows [view], the editor turns a picked entry into a
 * [NewKey] with [build] and saves it with `ProfileEdit.AddKey` / `ReplaceAction` / `SetGestureAction`.
 */
interface ActionCatalog {
    fun view(platform: Platform): ActionCatalogView

    fun build(entryId: String, params: ActionParams, context: CatalogContext): CatalogBuild

    /** multi-step.ts `describeAction`. */
    fun describe(action: JsonObject, platform: Platform): ActionSummary

    /** multi-step.ts `loadKeySteps`. */
    fun keySteps(config: ProfileConfig, keyId: String, gesture: KeyGesture, platform: Platform): KeyStepsResult

    /** multi-step.ts `assembleSteps`: [steps] (with [delayMs] between actions) for [keyId]'s [gesture]. */
    fun assembleSteps(
        config: ProfileConfig,
        keyId: String?,
        gesture: KeyGesture,
        steps: List<StepRequest>,
        delayMs: Int,
        context: CatalogContext,
    ): StepsBuild

    /** multi-step.ts `describeStep`: builds and describes one new step (not [StepRequest.Keep]). */
    fun describeStep(request: StepRequest, context: CatalogContext): StepDescription =
        StepDescription.Refused("Only new steps can be described.")
}
