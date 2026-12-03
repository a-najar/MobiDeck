package dev.youdroid.mobideck.desktop.app.strip

import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.strip.ControlId
import dev.youdroid.mobideck.desktop.server.strip.RegionSource
import dev.youdroid.mobideck.desktop.server.strip.StripApi
import dev.youdroid.mobideck.desktop.server.strip.StripPreview
import dev.youdroid.mobideck.desktop.server.strip.stripConfigOf
import dev.youdroid.mobideck.protocol.ServerMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** The profile's strip switches as the screen shows them. */
data class StripSettings(val enabled: Boolean, val escape: Boolean, val functionKeys: Boolean, val controls: List<ControlId>)

/** One row of the control list: tick to show, arrows to order (renderer.ts `renderStripSettings`). */
data class StripControlRow(val id: ControlId, val name: String, val icon: String, val shown: Boolean, val canMoveLeft: Boolean, val canMoveRight: Boolean)

/** One chip of the preview bar, like the Touch Bar: a picture alone when there is one, else the label. */
data class StripChip(
    val kind: Kind,
    val label: String,
    val icon: String? = null,
    val glyph: String? = null,
    /** Sliders: 0..1. */
    val value: Double? = null,
    /** Scrubbers: the first few glyphs. */
    val glyphs: String? = null,
    /** A button's `#RRGGBB` accent. */
    val background: String? = null,
) {
    enum class Kind { Button, Slider, Scrubber }
}

/** The preview bar: Esc, fn, the app region and the control strip. */
data class StripBar(val escape: StripChip?, val functionKeys: Boolean, val items: List<StripChip>, val controls: List<StripChip>)

data class StripUiState(
    val preview: StripPreview,
    /** Null while the deck can't be edited ([unavailable] says why). */
    val settings: StripSettings? = null,
    val unavailable: String? = null,
    /** The last change was refused or hit a conflict; user-facing. */
    val error: String? = null,
    /** A change is being saved; the switches wait for it. */
    val busy: Boolean = false,
) {
    val bar: StripBar get() = stripBar(preview.message)

    val disabled: Boolean get() = preview.source == RegionSource.Disabled

    /** "Safari — built-in buttons for this app" (renderer.ts `appText`). */
    val appText: String
        get() = "${preview.message.appOrNull()?.name ?: "No app detected yet"} — ${sourceText(preview.source)}"

    val statusText: String
        get() = if (preview.watching) {
            "Follows the app in front on this computer. Switch to another app to see its strip (MobiDeck’s own window is ignored)."
        } else {
            "Follows the app in front while a phone is connected or this screen is open."
        }

    /** Shown controls in their order, then the others. */
    val controlRows: List<StripControlRow>
        get() {
            val settings = settings ?: return emptyList()
            val shown = settings.controls
            return (shown + ControlId.entries.filterNot { it in shown }).map { id ->
                val index = shown.indexOf(id)
                val (name, icon) = StripViewModel.CONTROL_FACES.getValue(id)
                StripControlRow(id, name, icon, index >= 0, settings.enabled && index > 0, settings.enabled && index >= 0 && index < shown.lastIndex)
            }
        }
}

/**
 * The Touch strip screen's state holder: the live preview from [StripApi] and the profile's strip
 * switches from [DeckEditorApi], edited with [ProfileEdit.SetStrip]. While the screen is visible
 * ([setVisible]) the strip follows the app in front even with no phone connected; that hold starts
 * helper processes, so it is applied on [io], in order.
 */
class StripViewModel(
    private val strip: StripApi,
    private val editor: DeckEditorApi,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val error = MutableStateFlow<String?>(null)
    private val busy = MutableStateFlow(false)
    private val visible = MutableStateFlow(false)

    val state: StateFlow<StripUiState> = combine(strip.preview, editor.deck, error, busy) { preview, deck, error, busy ->
        val ready = deck as? DeckDocument.Ready
        StripUiState(
            preview = preview,
            settings = ready?.let { stripConfigOf(it.config) }?.let { StripSettings(it.enabled, it.escape, it.functionKeys, it.controls) },
            unavailable = (deck as? DeckDocument.Unavailable)?.message,
            error = error,
            busy = busy,
        )
    }.stateIn(scope, SharingStarted.Eagerly, StripUiState(strip.preview.value))

    init {
        // One collector, so holds apply in order; the initial `false` is skipped (nothing holds the strip yet).
        var held = false
        visible.onEach { shown ->
            if (shown != held) {
                held = shown
                strip.holdPreview(shown)
            }
        }.launchIn(CoroutineScope(scope.coroutineContext + io))
    }

    /** The screen is shown / hidden (the reference holds the preview while its tab is visible). */
    fun setVisible(shown: Boolean) {
        visible.value = shown
    }

    fun setEnabled(on: Boolean) = save(ProfileEdit.SetStrip(enabled = on))

    fun setEscape(on: Boolean) = save(ProfileEdit.SetStrip(escape = on))

    fun setFunctionKeys(on: Boolean) = save(ProfileEdit.SetStrip(functionKeys = on))

    /** Ticks / unticks [id]: a newly shown control goes to the right end. */
    fun toggleControl(id: ControlId) {
        val controls = state.value.settings?.controls ?: return
        save(ProfileEdit.SetStrip(controls = (if (id in controls) controls - id else controls + id).map { it.wire }))
    }

    /** Moves a shown control one place left ([delta] -1) or right (+1). */
    fun moveControl(id: ControlId, delta: Int) {
        val controls = state.value.settings?.controls?.toMutableList() ?: return
        val from = controls.indexOf(id)
        val to = from + delta
        if (from < 0 || to !in controls.indices) return
        controls[from] = controls[to].also { controls[to] = controls[from] }
        save(ProfileEdit.SetStrip(controls = controls.map { it.wire }))
    }

    fun dismissError() {
        error.value = null
    }

    private fun save(edit: ProfileEdit.SetStrip) {
        if (busy.value || state.value.settings == null) return
        busy.value = true
        scope.launch {
            try {
                error.value = when (val result = editor.apply(edit)) {
                    is EditResult.Applied -> null
                    is EditResult.Rejected -> result.message
                    is EditResult.Conflict -> result.message
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error.value = SAVE_FAILED // an editor failure it did not map to a result
            } finally {
                busy.value = false
            }
        }
    }

    companion object {
        const val SAVE_FAILED = "Could not save the strip. Try again, or open profile.json to check it."

        val CONTROL_FACES: Map<ControlId, Pair<String, String>> = mapOf(
            ControlId.Brightness to ("Brightness" to "brightness"),
            ControlId.Volume to ("Volume" to "volume"),
            ControlId.Mute to ("Mute" to "mute"),
            ControlId.PlayPause to ("Play/Pause" to "play-pause"),
            ControlId.Previous to ("Previous" to "previous"),
            ControlId.Next to ("Next" to "next"),
        )
    }
}

/** renderer.ts `SOURCE_TEXT`. */
fun sourceText(source: RegionSource): String = when (source) {
    RegionSource.ProfileApp -> "your buttons from profile.json"
    RegionSource.BuiltInApp -> "built-in buttons for this app"
    RegionSource.ProfileItems -> "your default buttons from profile.json"
    RegionSource.Fallback -> "media buttons (no special buttons for this app)"
    RegionSource.Disabled -> "the strip is off"
}

/** The wire strip as preview chips. PURE. */
fun stripBar(message: ServerMessage.Strip): StripBar = StripBar(
    escape = stripChip(message.escape),
    functionKeys = message.functionKeys,
    items = message.items.mapNotNull(::stripChip),
    controls = message.controls.mapNotNull(::stripChip),
)

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private const val SCRUBBER_PREVIEW_GLYPHS = 5

private fun stripChip(element: JsonElement): StripChip? {
    val item = element as? JsonObject ?: return null
    val kind = when (item.text("kind")) {
        "slider" -> StripChip.Kind.Slider
        "scrubber" -> StripChip.Kind.Scrubber
        "button" -> StripChip.Kind.Button
        else -> return null
    }
    val glyphs = (item["items"] as? List<*>)?.mapNotNull { (it as? JsonObject)?.text("glyph") }?.take(SCRUBBER_PREVIEW_GLYPHS)?.joinToString("")
    return StripChip(
        kind = kind,
        label = item.text("label").orEmpty(),
        icon = item.text("icon"),
        glyph = item.text("glyph"),
        value = (item["value"] as? JsonPrimitive)?.doubleOrNull,
        glyphs = glyphs,
        background = item.text("background"),
    )
}
