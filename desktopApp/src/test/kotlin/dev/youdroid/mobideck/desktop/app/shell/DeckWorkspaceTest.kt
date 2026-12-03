package dev.youdroid.mobideck.desktop.app.shell

import dev.youdroid.mobideck.desktop.app.actions.ActionPickerUiState
import dev.youdroid.mobideck.desktop.app.actions.KeyActions
import dev.youdroid.mobideck.desktop.app.actions.MultiStepUiState
import dev.youdroid.mobideck.desktop.app.actions.PathChooser
import dev.youdroid.mobideck.desktop.app.actions.PickTarget
import dev.youdroid.mobideck.desktop.app.actions.PickerTab
import dev.youdroid.mobideck.desktop.app.editor.ActionPickTarget
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.ReferenceActionCatalog
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.fakes.FakeAppCatalog
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@OptIn(ExperimentalCoroutinesApi::class)
class DeckWorkspaceTest {
    private fun TestScope.keyActions() = KeyActions(
        FakeDeckEditorApi(), ReferenceActionCatalog(), FakeAppCatalog(), Platform.Mac,
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)), PathChooser { null },
    )

    @Test
    fun `the picker panel wins over the steps editor, which wins over the gestures panel`() {
        val closed = ActionPickerUiState()
        assertEquals(WorkspacePanel.None, workspacePanel(closed, MultiStepUiState()))
        assertEquals(WorkspacePanel.Picker, workspacePanel(ActionPickerUiState(target = PickTarget.AddKey("main")), MultiStepUiState()))
    }

    @Test
    fun `the editor's picker hooks open the matching picker targets`() = runTest {
        val actions = keyActions()
        val host = KeyActionsPickerHost(actions)

        host.pick(ActionPickTarget.AddKey("stream", 3), "", isApp = false)
        assertEquals(PickTarget.AddKey("stream", 3), actions.picker.state.value.target)

        host.pick(ActionPickTarget.KeyAction("site", KeyGesture.Tap), "Docs", isApp = true)
        assertEquals(PickTarget.Change("site", "Docs"), actions.picker.state.value.target)
        assertEquals(PickerTab.Apps, actions.picker.state.value.tab)

        host.pick(ActionPickTarget.KeyAction("play", KeyGesture.Double), "Play", isApp = false)
        assertEquals(PickTarget.Gesture("play", "Play", KeyGesture.Double), actions.picker.state.value.target)

        actions.picker.close()
        host.editSteps("play", KeyGesture.Tap)
        assertNotNull(actions.steps.state.value.editor)
        assertEquals(WorkspacePanel.Steps, workspacePanel(actions.picker.state.value, actions.steps.state.value))
    }
}
