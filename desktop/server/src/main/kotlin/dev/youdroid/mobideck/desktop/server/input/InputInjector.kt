package dev.youdroid.mobideck.desktop.server.input

/**
 * v1.4 remote input (trackpad and keyboard mode). Reference: desktop-companion/src/remote-input
 * (service.ts `RemoteInput`, commands.ts, mac-helper.ts JXA, windows-helper.ts PowerShell).
 *
 * Contract (as in the reference):
 * - The server has already checked that `pointer` / `keyboard` are advertised, validated and clamped
 *   every value (deltas ±1000) and applied the rate limits. The injector keeps its own on/off switch
 *   too ([setEnabled], from settings.json `remoteInput.enabled`): input already queued when the user
 *   switches remote input off is refused, never posted.
 * - Implementations scale pointer/scroll by [setPointerSpeed], post events in call order, and
 *   release a button left down for 10 s without its up, and everything on [releaseAll].
 * - The real implementation drives the reference's long-lived helper process (the JXA / PowerShell
 *   scripts, shipped as resources) over stdin; `MD_INPUT_DRY_RUN`-style dry runs never move the
 *   real pointer.
 */
interface InputInjector {
    fun setPointerSpeed(multiplier: Double)

    /**
     * settings.json `remoteInput.enabled` (service.ts `setSettings`). While off every event is
     * refused with [REMOTE_INPUT_OFF], except letting go of a held button. Switching off releases
     * held buttons and stops the helper; a fresh one starts on the first event after switching on.
     */
    fun setEnabled(enabled: Boolean)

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

/** service.ts `REMOTE_INPUT_OFF`. */
const val REMOTE_INPUT_OFF = "Remote input is turned off on the computer"

data class InputOutcome(val ok: Boolean, val message: String? = null) {
    companion object {
        val OK = InputOutcome(ok = true)
    }
}

enum class PointerButton(val wire: String) { Left("left"), Right("right"), Middle("middle") }

enum class ClickState(val wire: String) { Click("click"), Down("down"), Up("up") }

enum class Modifier(val wire: String) { Cmd("cmd"), Ctrl("ctrl"), Alt("alt"), Shift("shift"), Win("win") }
