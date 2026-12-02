package dev.youdroid.mobideck.domain.remote

/** PROTOCOL.md v1.4 remote input (trackpad & keyboard mode). [wire] is the value on the wire. */
enum class PointerButton(val wire: String) { Left("left"), Right("right"), Middle("middle") }

enum class ClickState(val wire: String) { Click("click"), Down("down"), Up("up") }

enum class KeyModifier(val wire: String) { Cmd("cmd"), Ctrl("ctrl"), Alt("alt"), Shift("shift"), Win("win") }

object RemoteInputRules {
    /** Client coalesces pointer/scroll moves to at most this many messages per second. */
    const val MAX_MOTION_MESSAGES_PER_SECOND = 60
    const val MAX_DELTA = 1000f
    const val MAX_TYPE_TEXT = 256

    /** Key names `typeKey` accepts (the desktop's hotkey vocabulary, modifiers excluded). */
    val TYPE_KEY_NAMES: Set<String> = buildSet {
        ('a'..'z').forEach { add(it.toString()) }
        ('0'..'9').forEach { add(it.toString()) }
        (1..24).forEach { add("f$it") }
        addAll(listOf("[", "]", "/"))
        addAll(
            listOf(
                "enter", "tab", "space", "escape", "backspace", "delete",
                "up", "down", "left", "right", "home", "end", "pageup", "pagedown",
            ),
        )
    }

    /** Text the desktop accepts in one `typeText`: no control characters except newline and tab. */
    fun isTypeable(text: String): Boolean =
        text.isNotEmpty() && text.length <= MAX_TYPE_TEXT &&
            text.none { (it < ' ' && it != '\n' && it != '\t') || it == '\u007f' }
}
