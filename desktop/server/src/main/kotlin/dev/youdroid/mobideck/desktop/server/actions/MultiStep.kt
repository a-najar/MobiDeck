package dev.youdroid.mobideck.desktop.server.actions

/**
 * v1.4 multi-step keys: the step model the editor works on. Reference:
 * desktop-companion/src/multi-step.ts (`stepsOf`, `mergeForPlatform`). The editor-facing parts
 * that depend on the action catalogue (`assembleSteps`, `describeAction`, IPC parsing) move with
 * the deck editor in phase 2.
 */
object MultiStep {
    /** The steps of a key's action on one platform, and the pause between them. */
    data class KeySteps(val steps: List<Action>, val delayMs: Int)

    /** The current steps of [action] on [platform]: a multi's steps, or the action itself as one step. */
    fun stepsOf(action: Action?, platform: Platform): KeySteps = when (action) {
        null -> KeySteps(emptyList(), ActionValidator.DEFAULT_MULTI_DELAY_MS)
        // Only this computer's side can be edited here; the other side is left as it is.
        is Action.PlatformVariant -> action.side(platform)?.let { stepsOf(it, platform) } ?: KeySteps(emptyList(), ActionValidator.DEFAULT_MULTI_DELAY_MS)
        is Action.Multi -> KeySteps(action.actions, action.delayMs)
        else -> KeySteps(listOf(action), ActionValidator.DEFAULT_MULTI_DELAY_MS)
    }

    /**
     * Where to write [next] so the other platform's variant survives: when the key had a platform
     * variant and [next] is not one itself, only this computer's side is replaced.
     */
    fun mergeForPlatform(previous: Action?, next: Action, platform: Platform): Action {
        if (previous !is Action.PlatformVariant || next is Action.PlatformVariant) return next
        return when (platform) {
            Platform.Mac -> previous.copy(mac = next)
            Platform.Windows -> previous.copy(windows = next)
            Platform.Unsupported -> next
        }
    }
}
