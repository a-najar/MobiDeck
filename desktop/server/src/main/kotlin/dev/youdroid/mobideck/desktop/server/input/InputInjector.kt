package dev.youdroid.mobideck.desktop.server.input

/**
 * v1.4 remote input (trackpad and keyboard mode). Reference: desktop-companion/src/remote-input
 * (service.ts `RemoteInput`, commands.ts, mac-helper.ts JXA, windows-helper.ts PowerShell).
 *
 * Contract (as in the reference):
 * - The server has already checked that remote input is on (`settings.json`), validated and clamped
 *   every value (deltas ±1000) and applied the rate limits.
 * - Implementations scale pointer/scroll by [setPointerSpeed], post events in call order, and
 *   release a button left down for 10 s without its up, and everything on [releaseAll].
 * - The real implementation drives the reference's long-lived helper process (the JXA / PowerShell
 *   scripts, shipped as resources) over stdin; `MD_INPUT_DRY_RUN`-style dry runs never move the
 *   real pointer.
 */
interface InputInjector {
    fun setPointerSpeed(multiplier: Double)

    suspend fun pointer(dx: Double, dy: Double): InputOutcome

    /** dy > 0 scrolls towards the end of the document. */
    suspend fun scroll(dx: Double, dy: Double): InputOutcome

    suspend fun click(button: PointerButton, state: ClickState): InputOutcome

    suspend fun typeText(text: String): InputOutcome

    /** One hotkey key name (actions/keys.ts) plus unique modifiers. */
    suspend fun typeKey(key: String, modifiers: List<Modifier>): InputOutcome

    /** A connection that used input closed: release held buttons and modifiers. */
    fun releaseAll()

    fun close()
}

data class InputOutcome(val ok: Boolean, val message: String? = null) {
    companion object {
        val OK = InputOutcome(ok = true)
    }
}

enum class PointerButton(val wire: String) { Left("left"), Right("right"), Middle("middle") }

enum class ClickState(val wire: String) { Click("click"), Down("down"), Up("up") }

enum class Modifier(val wire: String) { Cmd("cmd"), Ctrl("ctrl"), Alt("alt"), Shift("shift"), Win("win") }
