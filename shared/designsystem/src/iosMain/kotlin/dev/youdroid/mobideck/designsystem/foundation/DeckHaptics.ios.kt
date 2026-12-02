package dev.youdroid.mobideck.designsystem.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle
import platform.UIKit.UISelectionFeedbackGenerator
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

// iOS (UIKit feedback generators) implementation of [DeckHaptics]. The event model is common (DeckHaptics.kt).

@Composable
actual fun rememberDeckHapticsFactory(): DeckHapticsFactory = remember { IosDeckHapticsFactory }

private val IosDeckHapticsFactory = DeckHapticsFactory { intensity, releaseClick ->
    if (intensity <= 0f) DeckHaptics.None else UIKitDeckHaptics(intensity.coerceIn(0f, 1f), releaseClick)
}

/**
 * Taptic Engine haptics. A rigid impact for the key's bottom-out (the closest thing to a mechanical
 * switch), a soft one for its release, the selection tick for slider detents. Light/Medium/Strong
 * scale every impact through `impactOccurredWithIntensity`. Generators are main-thread objects; the
 * Deck calls [perform] from composition/input callbacks, which run on the main thread.
 */
private class UIKitDeckHaptics(private val intensity: Float, private val releaseClick: Boolean) : DeckHaptics {

    private val rigid = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleRigid)
    private val soft = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleSoft)
    private val heavy = UIImpactFeedbackGenerator(UIImpactFeedbackStyle.UIImpactFeedbackStyleHeavy)
    private val selection = UISelectionFeedbackGenerator()

    init {
        // Wakes the Taptic Engine so the first key press isn't late.
        rigid.prepare()
    }

    override fun perform(event: DeckHapticEvent) {
        when (event) {
            DeckHapticEvent.KeyDown, DeckHapticEvent.Toggle -> rigid.fire(1f)
            DeckHapticEvent.KeyUp -> if (releaseClick) soft.fire(RELEASE_SCALE)
            DeckHapticEvent.Detent -> selection.selectionChanged()
            DeckHapticEvent.Edge, DeckHapticEvent.Hold -> heavy.fire(1f)
            DeckHapticEvent.Grab -> rigid.fire(GRAB_SCALE)
            DeckHapticEvent.DoubleTap -> {
                // Two crisp clicks, so a double-tap never feels like one press.
                rigid.fire(1f)
                dispatch_after(dispatch_time(DISPATCH_TIME_NOW, DOUBLE_CLICK_GAP_NS), dispatch_get_main_queue()) { rigid.fire(1f) }
            }
        }
    }

    private fun UIImpactFeedbackGenerator.fire(scale: Float) {
        impactOccurredWithIntensity((scale * intensity).coerceIn(MIN_INTENSITY, 1f).toDouble())
        prepare()
    }

    private companion object {
        const val RELEASE_SCALE = 0.55f
        const val GRAB_SCALE = 0.8f
        const val MIN_INTENSITY = 0.05f
        const val DOUBLE_CLICK_GAP_NS = 70_000_000L
    }
}
