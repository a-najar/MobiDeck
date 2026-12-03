package dev.youdroid.mobideck.desktop.app.settings

import dev.youdroid.mobideck.desktop.server.settings.DesktopSettings
import java.util.Locale
import kotlin.math.roundToInt

// Pure presentation rules of the Settings screen. Reference: app/renderer/remote-input.ts (the
// pointer-speed range input: 0.25..4, step 0.25, label "1.5×") and renderer.ts (Accessibility help).

/** The pointer-speed slider's step (index.html `#ri-speed` `step="0.25"`). */
const val POINTER_SPEED_STEP = 0.25

private const val SPEED_RANGE = DesktopSettings.MAX_POINTER_SPEED - DesktopSettings.MIN_POINTER_SPEED

/** One step of the 0..1 slider. */
val POINTER_SPEED_SLIDER_STEP: Float = (POINTER_SPEED_STEP / SPEED_RANGE).toFloat()

/** Where [speed] sits on the 0..1 slider. */
fun pointerSpeedFraction(speed: Double): Float =
    ((speed.coerceIn(DesktopSettings.MIN_POINTER_SPEED, DesktopSettings.MAX_POINTER_SPEED) - DesktopSettings.MIN_POINTER_SPEED) / SPEED_RANGE).toFloat()

/** The speed at slider position [fraction], snapped to [POINTER_SPEED_STEP] like the range input. */
fun pointerSpeedAt(fraction: Float): Double {
    val raw = DesktopSettings.MIN_POINTER_SPEED + fraction.coerceIn(0f, 1f) * SPEED_RANGE
    val steps = ((raw - DesktopSettings.MIN_POINTER_SPEED) / POINTER_SPEED_STEP).roundToInt()
    return (DesktopSettings.MIN_POINTER_SPEED + steps * POINTER_SPEED_STEP).coerceIn(DesktopSettings.MIN_POINTER_SPEED, DesktopSettings.MAX_POINTER_SPEED)
}

/** remote-input.ts `speedLabel`: `speed.toFixed(2).replace(/0$/, '')` + "×" — "1.0×", "0.25×", "1.5×". */
fun pointerSpeedLabel(speed: Double): String = String.format(Locale.ROOT, "%.2f", speed).removeSuffix("0") + "×"

/** renderer.ts `a11y-help`: what to do when Accessibility is not granted to [app]. */
fun accessibilityHelp(app: String): String =
    "Turn on “$app” in System Settings › Privacy & Security › Accessibility, then quit and reopen $app."

/** Phase 6: what to do when macOS registered the login item but waits for the user's OK. */
fun loginApprovalHelp(app: String): String =
    "macOS registered it but waits for your OK: turn on “$app” in System Settings › General › Login Items › Allow in the Background."
