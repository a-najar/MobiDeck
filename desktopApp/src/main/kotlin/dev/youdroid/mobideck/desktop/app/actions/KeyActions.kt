package dev.youdroid.mobideck.desktop.app.actions

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.apps.InstalledAppsApi
import dev.youdroid.mobideck.desktop.server.catalog.ActionCatalog
import dev.youdroid.mobideck.desktop.server.catalog.PickedPaths
import dev.youdroid.mobideck.desktop.server.editor.DeckEditorApi
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * The deck editor's entry point to everything about what keys DO: the action picker and the
 * multi-step editor (with the hold / double-tap panel), wired to each other. The editor calls the
 * `pick…` / `edit…` hooks and draws [ActionPicker] and [MultiStepEditor] / [GesturesPanel] from the
 * two view models' states; saved edits come back through [onEvent] and [events] (select the key,
 * show a note).
 */
class KeyActions(
    editor: DeckEditorApi,
    catalog: ActionCatalog,
    apps: InstalledAppsApi,
    platform: Platform,
    scope: CoroutineScope,
    pathChooser: PathChooser = AwtPathChooser,
    onEvent: (KeyActionsEvent) -> Unit = {},
) {
    private val pickedPaths = PickedPaths()
    private val mutableEvents = MutableSharedFlow<KeyActionsEvent>(extraBufferCapacity = EVENT_BUFFER)

    /** Saved / conflict events for the editor (also delivered to the constructor's `onEvent`). */
    val events: SharedFlow<KeyActionsEvent> = mutableEvents.asSharedFlow()

    private val emit: (KeyActionsEvent) -> Unit = { event ->
        mutableEvents.tryEmit(event)
        onEvent(event)
    }

    val steps: MultiStepEditorViewModel = MultiStepEditorViewModel(
        editor = editor,
        catalog = catalog,
        context = AppCatalogContext(platform, pickedPaths, apps),
        scope = scope,
        openStepPicker = { picker.open(PickTarget.Step, PickerTab.Actions) },
        openGesturePicker = { keyId, label, gesture -> picker.open(PickTarget.Gesture(keyId, label, gesture), PickerTab.Actions) },
        onEvent = emit,
    )

    val picker: ActionPickerViewModel = ActionPickerViewModel(
        editor = editor,
        catalog = catalog,
        apps = apps,
        platform = platform,
        scope = scope,
        pathChooser = pathChooser,
        pickedPaths = pickedPaths,
        steps = steps,
        openNewSteps = steps::openForNewKey,
        onEvent = emit,
    )

    /** "+" on an empty slot / "Add key": the picker for a new key on [pageId]. */
    fun pickForNewKey(pageId: String, slot: Int? = null, tab: PickerTab = PickerTab.Actions) = picker.open(PickTarget.AddKey(pageId, slot), tab)

    /** "Change…" on a key: what it does (apps tab first for app keys, like the Electron window). */
    fun pickForKey(keyId: String, label: String, isApp: Boolean = false) =
        picker.open(PickTarget.Change(keyId, label), if (isApp) PickerTab.Apps else PickerTab.Actions)

    /** The EDITOR-UI hook `onPickAction(keyId, gesture)`: tap → change the action, hold / double → that gesture. */
    fun onPickAction(keyId: String, label: String, gesture: KeyGesture) = when (gesture) {
        KeyGesture.Tap -> pickForKey(keyId, label)
        else -> picker.open(PickTarget.Gesture(keyId, label, gesture), PickerTab.Actions)
    }

    /** "Steps…": the multi-step editor for a key's tap / hold / double-tap. */
    fun editSteps(keyId: String, gesture: KeyGesture = KeyGesture.Tap) = steps.openForKey(keyId, gesture)

    /** "Hold and double-tap…" panel of a key. */
    fun openGestures(keyId: String) = steps.openGestures(keyId)

    private companion object {
        const val EVENT_BUFFER = 8
    }
}
