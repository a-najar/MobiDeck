package dev.youdroid.mobideck.desktop.app.actions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.server.catalog.StepView
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture

/** Intents of [MultiStepEditor] and [GesturesPanel], bound to [MultiStepEditorViewModel]. */
class MultiStepActions(
    val close: () -> Unit,
    val requestStep: () -> Unit,
    val addPause: () -> Unit,
    val setPause: (Int, String) -> Unit,
    val move: (Int, Int) -> Unit,
    val remove: (Int) -> Unit,
    val setDelay: (String) -> Unit,
    val setLabel: (String) -> Unit,
    val save: () -> Unit,
    val closeGestures: () -> Unit,
    val chooseGestureAction: (KeyGesture) -> Unit,
    val editGestureSteps: (KeyGesture) -> Unit,
    val removeGestureAction: (KeyGesture) -> Unit,
) {
    companion object {
        fun of(vm: MultiStepEditorViewModel) = MultiStepActions(
            vm::close, vm::requestStep, vm::addPause, vm::setPause, vm::move, vm::remove, vm::setDelay, vm::setLabel, vm::save,
            vm::closeGestures, vm::chooseGestureAction, vm::editGestureSteps, vm::removeGestureAction,
        )

        /** No-op intents (screenshots, previews). */
        val NONE = MultiStepActions({}, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

/**
 * The multi-step editor panel: the step list (reorder, delete, edit pauses), "Add step…" (opens the
 * picker) and "Add pause", the pause between steps, the label (tap / new key), and Save. Reference:
 * the `#steps-editor` dialog of desktop-companion/app/renderer (multistep.ts).
 */
@Composable
fun MultiStepEditor(state: StepsEditorUi, actions: MultiStepActions, modifier: Modifier = Modifier, busy: Boolean = false) {
    val spacing = DeckTheme.spacing
    val colors = DeckTheme.colors
    DeckSurface(modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.fillMaxSize().padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.md)) {
            PanelHeader(state.title, onClose = actions.close)
            DeckText(state.hint, style = DeckTheme.typography.caption, color = colors.textMuted)
            if (state.steps.isEmpty()) {
                DeckText("No steps yet. Add an action or a pause.", style = DeckTheme.typography.body, color = colors.textSecondary)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = state.steps.isNotEmpty())) {
                itemsIndexed(state.steps) { index, step -> StepRow(index, step, state.steps.size, state.maxPauseMs, actions) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                DeckButton("Add step…", onClick = actions.requestStep, variant = DeckButtonVariant.Secondary, enabled = state.canAdd)
                DeckButton("Add pause", onClick = actions.addPause, variant = DeckButtonVariant.Ghost, enabled = state.canAdd)
            }
            DeckDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.lg)) {
                FormField("Pause between steps (ms)", Modifier.weight(1f)) {
                    DeckTextField(state.delayText, actions.setDelay, modifier = Modifier.fillMaxWidth())
                }
                if (state.showLabel) {
                    FormField("Label", Modifier.weight(1f)) { DeckTextField(state.label, actions.setLabel, modifier = Modifier.fillMaxWidth()) }
                }
            }
            if (state.totalText.isNotEmpty()) {
                DeckText(state.totalText, style = DeckTheme.typography.caption, color = if (state.totalTooLong) colors.danger else colors.textMuted)
            }
            state.error?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                Spacer(Modifier.weight(1f))
                DeckButton("Cancel", onClick = actions.close, variant = DeckButtonVariant.Secondary)
                DeckButton("Save", onClick = actions.save, enabled = !busy)
            }
        }
    }
}

@Composable
private fun StepRow(index: Int, step: DraftStep, count: Int, maxPauseMs: Int, actions: MultiStepActions) {
    val spacing = DeckTheme.spacing
    val colors = DeckTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        DeckText("${index + 1}", style = DeckTheme.typography.label, color = colors.textMuted, modifier = Modifier.width(spacing.lg))
        when (val view = step.view) {
            is StepView.Delay -> {
                // The timer icon says "pause"; the docked panel's width goes to the milliseconds field.
                deckSymbol("timer")?.let { DeckIcon(it, contentDescription = "Pause", tint = colors.textSecondary) }
                DeckTextField(
                    step.pauseText ?: view.ms.toString(),
                    { actions.setPause(index, it) },
                    placeholder = "Pause",
                    modifier = Modifier.weight(1f),
                    errorText = if (step.invalid) "0–${maxPauseMs}" else null,
                )
                DeckText("ms", style = DeckTheme.typography.caption, color = colors.textMuted, maxLines = 1)
            }
            is StepView.Action -> {
                deckSymbol(view.summary.icon)?.let { DeckIcon(it, contentDescription = null, tint = colors.accent) }
                Column(Modifier.weight(1f)) {
                    DeckText(view.summary.title, style = DeckTheme.typography.bodyStrong, maxLines = 1)
                    view.summary.detail?.let { DeckText(it, style = DeckTheme.typography.caption, color = colors.textSecondary, maxLines = 1) }
                }
            }
        }
        Row {
            DeckIconButton(DeckIcons.ChevronRight, "Move step ${index + 1} up", { actions.move(index, -1) }, Modifier.rotate(UP_DEGREES), enabled = index > 0)
            DeckIconButton(DeckIcons.ChevronRight, "Move step ${index + 1} down", { actions.move(index, 1) }, Modifier.rotate(DOWN_DEGREES), enabled = index < count - 1)
            deckSymbol("close")?.let { DeckIconButton(it, "Remove step ${index + 1}", { actions.remove(index) }) }
        }
    }
}

/**
 * "Hold and double-tap": what a key does when held or tapped twice, with Choose / Steps / Remove.
 * Reference: the `#gestures` dialog of desktop-companion/app/renderer (multistep.ts).
 */
@Composable
fun GesturesPanel(state: GesturesUi, actions: MultiStepActions, modifier: Modifier = Modifier) {
    val spacing = DeckTheme.spacing
    val colors = DeckTheme.colors
    DeckSurface(modifier.fillMaxWidth(), color = colors.surface) {
        Column(Modifier.fillMaxWidth().padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.md)) {
            PanelHeader(state.title, onClose = actions.closeGestures)
            state.rows.forEachIndexed { index, row ->
                if (index > 0) DeckDivider()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
                    val icon = row.summary?.icon ?: if (row.gesture == KeyGesture.Hold) "timer" else "hand"
                    deckSymbol(icon)?.let { DeckIcon(it, contentDescription = null, tint = if (row.summary != null) colors.accent else colors.textMuted) }
                    Column(Modifier.weight(1f)) {
                        DeckText(row.name, style = DeckTheme.typography.bodyStrong)
                        DeckText(
                            row.summary?.let { summaryText(it.title, it.detail) } ?: row.emptyText,
                            style = DeckTheme.typography.caption,
                            color = if (row.summary != null) colors.textSecondary else colors.textMuted,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    DeckButton(
                        if (row.summary != null) "Change…" else "Choose action…",
                        onClick = { actions.chooseGestureAction(row.gesture) },
                        variant = DeckButtonVariant.Secondary,
                    )
                    DeckButton("Steps…", onClick = { actions.editGestureSteps(row.gesture) }, variant = DeckButtonVariant.Ghost)
                    if (row.summary != null) DeckButton("Remove", onClick = { actions.removeGestureAction(row.gesture) }, variant = DeckButtonVariant.Danger)
                }
            }
        }
    }
}

/** "Shortcut · ⌘C" (multistep.ts `summaryText`). */
fun summaryText(title: String, detail: String?): String = if (detail.isNullOrEmpty()) title else "$title · $detail"

private const val UP_DEGREES = -90f
private const val DOWN_DEGREES = 90f
