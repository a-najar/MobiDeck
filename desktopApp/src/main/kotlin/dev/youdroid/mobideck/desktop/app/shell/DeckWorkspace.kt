package dev.youdroid.mobideck.desktop.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.actions.ActionPicker
import dev.youdroid.mobideck.desktop.app.actions.ActionPickerActions
import dev.youdroid.mobideck.desktop.app.actions.ActionPickerUiState
import dev.youdroid.mobideck.desktop.app.actions.GesturesPanel
import dev.youdroid.mobideck.desktop.app.actions.MultiStepActions
import dev.youdroid.mobideck.desktop.app.actions.MultiStepEditor
import dev.youdroid.mobideck.desktop.app.actions.MultiStepUiState
import dev.youdroid.mobideck.desktop.app.editor.DeckEditorActions
import dev.youdroid.mobideck.desktop.app.editor.DeckEditorScreen
import dev.youdroid.mobideck.desktop.app.editor.DeckEditorUiState

/** Which side panel the deck workspace shows; the picker wins (it also picks a step for the steps editor). Pure. */
internal enum class WorkspacePanel { None, Picker, Steps, Gestures }

internal fun workspacePanel(picker: ActionPickerUiState, steps: MultiStepUiState): WorkspacePanel = when {
    picker.target != null -> WorkspacePanel.Picker
    steps.editor != null -> WorkspacePanel.Steps
    steps.gestures != null -> WorkspacePanel.Gestures
    else -> WorkspacePanel.None
}

/**
 * The Deck section: the deck editor, with the action picker / multi-step editor docked in the
 * inspector's place while one is open (the Electron window shows them as dialogs over the editor).
 * The panels close themselves when the deck switches or their key's action changes. Stateless.
 */
@Composable
fun DeckWorkspace(
    editor: DeckEditorUiState,
    editorActions: DeckEditorActions,
    picker: ActionPickerUiState,
    pickerActions: ActionPickerActions,
    steps: MultiStepUiState,
    stepsActions: MultiStepActions,
    modifier: Modifier = Modifier,
    /** STRIP-FOLLOW: the Follow panel under the grid. */
    follow: @Composable () -> Unit = {},
) {
    val panel = workspacePanel(picker, steps)
    Row(modifier.fillMaxSize()) {
        // The panel takes the inspector's place: at the default 900 dp window the grid keeps its room.
        Box(Modifier.weight(1f).fillMaxHeight()) { DeckEditorScreen(editor, editorActions, showInspector = panel == WorkspacePanel.None, follow = follow) }
        if (panel != WorkspacePanel.None) {
            Box(Modifier.width(DeckTheme.sizes.sidePanel).fillMaxHeight()) {
                when (panel) {
                    WorkspacePanel.Picker -> ActionPicker(picker, pickerActions)
                    WorkspacePanel.Steps -> steps.editor?.let { MultiStepEditor(it, stepsActions, busy = steps.busy) }
                    WorkspacePanel.Gestures -> steps.gestures?.let { GesturesPanel(it, stepsActions) }
                    WorkspacePanel.None -> Unit
                }
            }
        }
    }
}
