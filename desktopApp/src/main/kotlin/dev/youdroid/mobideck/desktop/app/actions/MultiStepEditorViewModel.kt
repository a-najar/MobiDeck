package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.ActionSummary
import dev.youdroid.mobideck.desktop.server.catalog.CatalogContext
import dev.youdroid.mobideck.desktop.server.catalog.KeyStepsResult
import dev.youdroid.mobideck.desktop.server.catalog.MultiStepLimits
import dev.youdroid.mobideck.desktop.server.catalog.StepDescription
import dev.youdroid.mobideck.desktop.server.catalog.StepRequest
import dev.youdroid.mobideck.desktop.server.catalog.StepView
import dev.youdroid.mobideck.desktop.server.catalog.StepsBuild
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.editor.DeckDocument
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.EditGuard
import dev.youdroid.mobideck.desktop.server.editor.EditResult
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.editor.guardConflict
import dev.youdroid.mobideck.desktop.server.editor.slugify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the steps editor is editing. */
sealed interface StepsTarget {
    data class Key(val keyId: String, val gesture: KeyGesture, val name: String) : StepsTarget

    data class NewKey(val pageId: String, val slot: Int? = null) : StepsTarget
}

/** One row of the step list: the request that produced it (sent on save) and what it shows. */
data class DraftStep(
    val request: StepRequest,
    val view: StepView,
    /** A pause's milliseconds as typed; null for actions. */
    val pauseText: String? = null,
    /** The typed pause is not a number in range; saving is refused until it is fixed. */
    val invalid: Boolean = false,
)

data class StepsEditorUi(
    val target: StepsTarget,
    val title: String,
    val hint: String,
    val steps: List<DraftStep> = emptyList(),
    val delayText: String,
    /** The tap's steps and new keys have a label field; hold / double-tap don't. */
    val showLabel: Boolean,
    val label: String = "",
    val totalText: String = "",
    val totalTooLong: Boolean = false,
    val canAdd: Boolean = true,
    val error: String? = null,
    /** Largest pause a step may have (for the field's hint). */
    val maxPauseMs: Int = 10_000,
)

/** One row of the "Hold and double-tap" panel. */
data class GestureRow(val gesture: KeyGesture, val name: String, val summary: ActionSummary?, val emptyText: String)

data class GesturesUi(val keyId: String, val title: String, val rows: List<GestureRow>)

data class MultiStepUiState(
    /** Null = the steps editor is closed. */
    val editor: StepsEditorUi? = null,
    /** Null = the gestures panel is closed. */
    val gestures: GesturesUi? = null,
    val busy: Boolean = false,
    /** A load / remove that failed (the editor itself shows its own [StepsEditorUi.error]). */
    val notice: String? = null,
)

/**
 * The multi-step editor and the "Hold and double-tap" panel. Like the picker it never builds an
 * action: rows hold [StepRequest]s (kept steps of the current action, catalogue entries, apps,
 * pauses) and the catalogue assembles and validates them on save. Reference:
 * desktop-companion/app/renderer/multistep.ts and the `setSteps` / `addSteps` edits of deck-service.ts.
 */
class MultiStepEditorViewModel(
    private val editor: DeckEditorApi,
    private val catalog: ActionCatalog,
    private val context: CatalogContext,
    private val scope: CoroutineScope,
    /** Opens the picker for one step; what is chosen comes back through [addStep]. */
    private val openStepPicker: () -> Unit = {},
    /** Opens the picker to give a key's hold / double-tap a single action. */
    private val openGesturePicker: (keyId: String, label: String, gesture: KeyGesture) -> Unit = { _, _, _ -> },
    private val onEvent: (KeyActionsEvent) -> Unit = {},
) : StepSink {
    private val platform: Platform = context.platform
    private val limits: MultiStepLimits = catalog.view(platform).multiStep
    private val labelLimit: Int = catalog.view(platform).limits.label

    /**
     * [guard]: what the steps editor was opened on (the deck, and the key's gesture action its kept
     * steps index into); [gesturesDeckId]: the deck the gestures panel was opened on.
     */
    private data class Local(
        val editor: StepsEditorUi? = null,
        val gestureKeyId: String? = null,
        val busy: Boolean = false,
        val notice: String? = null,
        val guard: EditGuard? = null,
        val gesturesDeckId: String? = null,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<MultiStepUiState> = combine(local, editor.deck, ::uiState)
        .stateIn(scope, SharingStarted.Eagerly, uiState(local.value, editor.deck.value))

    init {
        // Docked, not modal: close what no longer matches the deck (a switch, or the key's action
        // replaced through the picker), instead of saving a stale step list later.
        editor.deck.onEach(::closeIfStale).launchIn(scope)
    }

    // ---- opening ----

    fun openForKey(keyId: String, gesture: KeyGesture) {
        val config = editor.deck.value.readyConfig ?: return notice("The deck is not loaded yet.")
        when (val result = catalog.keySteps(config, keyId, gesture, platform)) {
            is KeyStepsResult.Refused -> notice(result.message)
            is KeyStepsResult.Loaded -> {
                val view = result.view
                val name = view.label.ifEmpty { keyId }
                val title = if (gesture == KeyGesture.Tap) "Steps of “$name”" else "${ActionPickerPresenter.GESTURE_NAMES.getValue(gesture)} on “$name”"
                val loaded = view.steps.mapIndexed { index, step -> DraftStep(StepRequest.Keep(index), step, (step as? StepView.Delay)?.ms?.toString()) }
                open(StepsTarget.Key(keyId, gesture, name), title, loaded, view.delayMs, if (gesture == KeyGesture.Tap) view.label else null, EditGuard.of(editor.deck.value, keyId, gesture))
            }
        }
    }

    fun openForNewKey(pageId: String, slot: Int? = null) =
        open(StepsTarget.NewKey(pageId, slot), "New multi-step key", emptyList(), limits.defaultDelayMs, label = "Steps", EditGuard.of(editor.deck.value))

    private fun open(target: StepsTarget, title: String, steps: List<DraftStep>, delayMs: Int, label: String?, guard: EditGuard?) {
        val hint = if (target is StepsTarget.Key && target.gesture != KeyGesture.Tap) {
            val how = if (target.gesture == KeyGesture.Hold) "held for half a second" else "tapped twice quickly"
            "Runs when the key is $how on the phone. One step is a plain action; more run one after another."
        } else {
            "Runs the steps one after another, top to bottom. Use the arrows to reorder."
        }
        val ui = StepsEditorUi(target, title, hint, steps, delayMs.toString(), showLabel = label != null, label = label.orEmpty(), maxPauseMs = limits.maxStepDelayMs)
        local.update { it.copy(editor = ui, notice = null, guard = guard) }
    }

    fun close() = local.update { it.copy(editor = null, guard = null) }

    // ---- editing the list ----

    /** Asks the picker for a step (it calls [addStep]). */
    fun requestStep() {
        editStepsUi { it.copy(error = null) }
        openStepPicker()
    }

    override suspend fun addStep(request: StepRequest): String? {
        val current = local.value.editor ?: return "The steps editor is closed."
        if (current.steps.size >= limits.maxSteps) return "A key can have at most ${limits.maxSteps} steps."
        return when (val described = catalog.describeStep(request, context)) {
            is StepDescription.Refused -> described.message
            is StepDescription.Described -> {
                editStepsUi { it.copy(steps = it.steps + DraftStep(request, described.step, (described.step as? StepView.Delay)?.ms?.toString()), error = null) }
                null
            }
        }
    }

    fun addPause() {
        val ms = minOf(DEFAULT_PAUSE_MS, limits.maxStepDelayMs)
        editStepsUi { ui ->
            if (ui.steps.size >= limits.maxSteps) ui else ui.copy(steps = ui.steps + DraftStep(StepRequest.Delay(ms), StepView.Delay(ms), ms.toString()))
        }
    }

    fun setPause(index: Int, text: String) = editStepsUi { ui ->
        val step = ui.steps.getOrNull(index) ?: return@editStepsUi ui
        if (step.pauseText == null) return@editStepsUi ui
        val ms = text.trim().toIntOrNull()?.takeIf { it in 0..limits.maxStepDelayMs }
        val next = if (ms == null) step.copy(pauseText = text, invalid = true) else DraftStep(StepRequest.Delay(ms), StepView.Delay(ms), text)
        ui.copy(steps = ui.steps.toMutableList().also { it[index] = next })
    }

    fun move(index: Int, delta: Int) = editStepsUi { it.copy(steps = moved(it.steps, index, delta), error = null) }

    fun remove(index: Int) = editStepsUi { ui -> ui.copy(steps = ui.steps.filterIndexed { i, _ -> i != index }, error = null) }

    fun setDelay(text: String) = editStepsUi { it.copy(delayText = text.filter(Char::isDigit).take(DELAY_DIGITS)) }

    fun setLabel(text: String) = editStepsUi { it.copy(label = text.take(labelLimit)) }

    fun save() {
        val ui = local.value.editor ?: return
        if (local.value.busy) return
        val delay = ui.delayText.toIntOrNull()
        val error = when {
            delay == null || delay !in 0..limits.maxDelayMs -> "The pause between steps must be 0–${limits.maxDelayMs} ms."
            ui.steps.isEmpty() -> "Add at least one step."
            ui.steps.none { it.view is StepView.Action } -> "Add at least one step that does something (not only pauses)."
            ui.steps.any { it.invalid } -> "Each pause must be 0–${limits.maxStepDelayMs} ms."
            totalPauseMs(ui.steps.map { it.view }, delay) > limits.maxTotalDelayMs -> "All pauses together can be at most ${limits.maxTotalDelayMs / MS_PER_S} s."
            else -> null
        }
        if (error != null || delay == null) return editStepsUi { it.copy(error = error) }
        val config = editor.deck.value.readyConfig ?: return editStepsUi { it.copy(error = "The deck is not loaded yet.") }
        val requests = ui.steps.map { it.request }
        val target = ui.target
        val keyId = (target as? StepsTarget.Key)?.keyId
        val gesture = (target as? StepsTarget.Key)?.gesture ?: KeyGesture.Tap
        val built = when (val result = catalog.assembleSteps(config, keyId, gesture, requests, delay, context)) {
            is StepsBuild.Refused -> return editStepsUi { it.copy(error = result.message) }
            is StepsBuild.Built -> result.action
        }
        val label = ui.label.trim()
        val edit = when (target) {
            is StepsTarget.Key -> ProfileEdit.SetGestureAction(target.keyId, target.gesture, built, label.takeIf { target.gesture == KeyGesture.Tap })
            is StepsTarget.NewKey -> ProfileEdit.AddKey(
                target.pageId,
                NewKey(idBase = "multi-${slugify(label, "steps")}", label = label.ifEmpty { "Steps" }, action = built),
                target.slot,
            )
        }
        val guard = local.value.guard
        local.update { it.copy(busy = true) }
        scope.launch {
            try {
                when (val result = editor.apply(edit, guard)) {
                    is EditResult.Rejected -> editStepsUi { it.copy(error = result.message) }
                    is EditResult.Conflict -> {
                        close()
                        onEvent(KeyActionsEvent.Conflict(result.message))
                    }
                    is EditResult.Applied -> {
                        close()
                        val note = (target as? StepsTarget.Key)?.gesture?.takeIf { it != KeyGesture.Tap }
                            ?.let { "${ActionPickerPresenter.GESTURE_NAMES.getValue(it)} action saved." }
                        onEvent(KeyActionsEvent.Saved(result.pageId, result.keyId, note))
                    }
                }
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    // ---- hold and double-tap ----

    fun openGestures(keyId: String) = local.update { it.copy(gestureKeyId = keyId, notice = null, gesturesDeckId = EditGuard.of(editor.deck.value)?.deckId) }

    fun closeGestures() = local.update { it.copy(gestureKeyId = null, gesturesDeckId = null) }

    fun chooseGestureAction(gesture: KeyGesture) {
        val gestures = state.value.gestures ?: return
        openGesturePicker(gestures.keyId, keyName(gestures.keyId), gesture)
    }

    fun editGestureSteps(gesture: KeyGesture) {
        val keyId = local.value.gestureKeyId ?: return
        openForKey(keyId, gesture)
    }

    fun removeGestureAction(gesture: KeyGesture) {
        val keyId = local.value.gestureKeyId ?: return
        val guard = local.value.gesturesDeckId?.let { EditGuard(it) }
        scope.launch {
            when (val result = editor.apply(ProfileEdit.ClearGestureAction(keyId, gesture), guard)) {
                is EditResult.Rejected -> notice(result.message)
                is EditResult.Conflict -> onEvent(KeyActionsEvent.Conflict(result.message))
                is EditResult.Applied -> onEvent(KeyActionsEvent.Saved(result.pageId, result.keyId))
            }
        }
    }

    fun dismissNotice() = local.update { it.copy(notice = null) }

    private fun closeIfStale(document: DeckDocument) {
        val current = document as? DeckDocument.Ready ?: return
        val now = local.value
        if (now.busy) return // our own save changes the deck; it closes the editor itself
        val stepsProblem = now.editor?.let { guardConflict(now.guard, current) }
        val gesturesSwitched = now.gestureKeyId != null && now.gesturesDeckId != null && now.gesturesDeckId != current.deckId
        if (stepsProblem == null && !gesturesSwitched) return
        local.update {
            it.copy(
                editor = if (stepsProblem != null) null else it.editor,
                guard = if (stepsProblem != null) null else it.guard,
                gestureKeyId = if (gesturesSwitched) null else it.gestureKeyId,
                gesturesDeckId = if (gesturesSwitched) null else it.gesturesDeckId,
            )
        }
        val switched = gesturesSwitched || now.guard?.deckId != current.deckId
        onEvent(KeyActionsEvent.Conflict(if (switched) PANEL_CLOSED_ON_SWITCH else STEPS_CLOSED_ON_CHANGE))
    }

    // ---- state ----

    private fun uiState(local: Local, document: DeckDocument): MultiStepUiState {
        val gestures = local.gestureKeyId?.let { gesturesUi(it, document.readyConfig) }
        return MultiStepUiState(local.editor?.withTotals(), gestures, local.busy, local.notice)
    }

    private fun gesturesUi(keyId: String, config: ProfileConfig?): GesturesUi? {
        val key = config?.findKey(keyId) ?: return null
        val rows = listOf(KeyGesture.Hold to key.holdAction, KeyGesture.Double to key.doubleAction).map { (gesture, action) ->
            GestureRow(
                gesture = gesture,
                name = ActionPickerPresenter.GESTURE_NAMES.getValue(gesture),
                summary = action?.let { catalog.describe(it, platform) },
                emptyText = if (gesture == KeyGesture.Hold) "Nothing: holding the key is a normal tap." else "Nothing: the phone sends every tap right away.",
            )
        }
        return GesturesUi(keyId, "Hold and double-tap · “${key.label.ifEmpty { key.id }}”", rows)
    }

    private fun StepsEditorUi.withTotals(): StepsEditorUi {
        val total = totalPauseMs(steps.map { it.view }, delayText.toIntOrNull() ?: 0)
        val text = if (steps.size > 1) {
            "Pauses add up to ${String.format(java.util.Locale.ROOT, "%.1f", total / MS_PER_S.toDouble())} s (at most ${limits.maxTotalDelayMs / MS_PER_S} s)."
        } else {
            ""
        }
        return copy(totalText = text, totalTooLong = total > limits.maxTotalDelayMs, canAdd = steps.size < limits.maxSteps)
    }

    private fun keyName(keyId: String): String = editor.deck.value.readyConfig?.findKey(keyId)?.label?.ifEmpty { null } ?: keyId

    private fun editStepsUi(change: (StepsEditorUi) -> StepsEditorUi) = local.update { state -> state.editor?.let { state.copy(editor = change(it)) } ?: state }

    private fun notice(message: String) = local.update { it.copy(notice = message) }

    companion object {
        /** The key's action was replaced (e.g. through the picker) while its steps were open. */
        const val STEPS_CLOSED_ON_CHANGE = "That key's action changed, so its steps editor was closed. Nothing was saved; open “Steps…” again."
        private const val DEFAULT_PAUSE_MS = 500
        private const val DELAY_DIGITS = 5
        private const val MS_PER_S = 1000

        /** Sum of every pause the list would make (same rule as the companion's validator). multistep.ts `totalPauseMs`. */
        fun totalPauseMs(steps: List<StepView>, delayMs: Int): Int {
            if (steps.size <= 1) return 0
            return delayMs * (steps.size - 1) + steps.sumOf { (it as? StepView.Delay)?.ms ?: 0 }
        }

        /** Moves item [from] by [delta] places; unchanged when out of range. multistep.ts `moved`. */
        fun <T> moved(items: List<T>, from: Int, delta: Int): List<T> {
            val to = from + delta
            if (from !in items.indices || to !in items.indices) return items
            return items.toMutableList().apply { add(to, removeAt(from)) }
        }
    }
}
