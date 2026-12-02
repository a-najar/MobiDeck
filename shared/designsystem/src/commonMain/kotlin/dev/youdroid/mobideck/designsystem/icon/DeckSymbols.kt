package dev.youdroid.mobideck.designsystem.icon

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * The named icons of PROTOCOL.md **v1.3** ("named icons, calm colours"): the desktop sends
 * `"icon": "<name>"` and the phone draws it from this set, so keys look the same on every
 * device instead of depending on the platform's emoji font.
 *
 * Same drawing rules as [DeckIcons]: 24×24 grid, 2px stroke, round caps and joins, ~3px
 * padding, monochrome (the black below is replaced by the tint). Line art everywhere, except
 * the media-transport shapes (play, pause, stop, skip, seek) and the record / run dots, which
 * are **solid** — a 2px outline of a small triangle reads as noise at key size. Solid shapes
 * are filled *and* stroked so their corners get the same 1px rounding as the line icons.
 *
 * Look an icon up with [deckSymbol]; [DECK_SYMBOL_NAMES] lists every supported name.
 */
fun deckSymbol(name: String?): ImageVector? = name?.let { SYMBOLS[it]?.value }

/** Every name in the PROTOCOL.md v1.3 table, in table order. */
val DECK_SYMBOL_NAMES: List<String> get() = SYMBOLS.keys.toList()

private val SYMBOLS: Map<String, Lazy<ImageVector>> = linkedMapOf(
    // media
    "play-pause" to lazy {
        symbol("play-pause") {
            solid("M4 6.5 L11.5 12 L4 17.5 Z")
            solid("M15 6.5 H16 V17.5 H15 Z M19 6.5 H20 V17.5 H19 Z")
        }
    },
    "play" to lazy { symbol("play") { solid("M7.5 5 L18.5 12 L7.5 19 Z") } },
    "pause" to lazy { symbol("pause") { solid("M6.5 5.5 H9.5 V18.5 H6.5 Z M14.5 5.5 H17.5 V18.5 H14.5 Z") } },
    "stop" to lazy { symbol("stop") { solid(roundRect(6.5f, 6.5f, 11f, 11f, 1f)) } },
    "previous" to lazy {
        symbol("previous") {
            solid("M6 6 H7 V18 H6 Z")
            solid("M18.5 6 L10.5 12 L18.5 18 Z")
        }
    },
    "next" to lazy {
        symbol("next") {
            solid("M17 6 H18 V18 H17 Z")
            solid("M5.5 6 L13.5 12 L5.5 18 Z")
        }
    },
    "rewind" to lazy { symbol("rewind") { solid("M11.5 6.5 L4 12 L11.5 17.5 Z M20 6.5 L12.5 12 L20 17.5 Z") } },
    "fast-forward" to lazy { symbol("fast-forward") { solid("M12.5 6.5 L20 12 L12.5 17.5 Z M4 6.5 L11.5 12 L4 17.5 Z") } },
    "shuffle" to lazy {
        symbol("shuffle") {
            line("M3.5 17 H6 C7 17 8 16.5 8.6 15.6 L13.4 8.4 C14 7.5 15 7 16 7 H20.5")
            line("M3.5 7 H6 C7 7 8 7.5 8.6 8.4 L9.6 9.9")
            line("M12.4 14.1 L13.4 15.6 C14 16.5 15 17 16 17 H20.5")
            line("M18 4.5 L20.5 7 L18 9.5 M18 14.5 L20.5 17 L18 19.5")
        }
    },
    "repeat" to lazy {
        symbol("repeat") {
            line("M17 3.5 L20 6.5 L17 9.5 M4 11.5 V10.5 A4 4 0 0 1 8 6.5 H20")
            line("M7 20.5 L4 17.5 L7 14.5 M20 12.5 V13.5 A4 4 0 0 1 16 17.5 H4")
        }
    },
    // audio
    "volume" to lazy {
        symbol("volume") {
            line(SPEAKER)
            line("M14.5 9 A4.5 4.5 0 0 1 14.5 15 M17.5 6 A8.5 8.5 0 0 1 17.5 18")
        }
    },
    "volume-down" to lazy {
        symbol("volume-down") {
            line(SPEAKER)
            line("M15 12 H20.5")
        }
    },
    "volume-up" to lazy {
        symbol("volume-up") {
            line(SPEAKER)
            line("M15 12 H20.5 M17.75 9.25 V14.75")
        }
    },
    "mute" to lazy {
        symbol("mute") {
            line(SPEAKER)
            line("M15 9.5 L20 14.5 M20 9.5 L15 14.5")
        }
    },
    "mic" to lazy { symbol("mic") { line(MIC) } },
    "mic-off" to lazy {
        symbol("mic-off") {
            line(MIC)
            line("M4 4 L20 20")
        }
    },
    // display
    "brightness" to lazy {
        symbol("brightness") {
            line(circle(12f, 12f, 3.5f))
            line(rays(inner = 6.5f, outer = 8.5f))
        }
    },
    "brightness-down" to lazy {
        symbol("brightness-down") {
            line(circle(12f, 12f, 3f))
            line(rays(inner = 6.5f, outer = 6.51f))
        }
    },
    "brightness-up" to lazy {
        symbol("brightness-up") {
            line(circle(12f, 12f, 3.5f))
            line(rays(inner = 6f, outer = 9f))
        }
    },
    "screenshot" to lazy {
        symbol("screenshot") {
            line(
                "M3.5 8 V5.5 A2 2 0 0 1 5.5 3.5 H8 M16 3.5 H18.5 A2 2 0 0 1 20.5 5.5 V8 " +
                    "M20.5 16 V18.5 A2 2 0 0 1 18.5 20.5 H16 M8 20.5 H5.5 A2 2 0 0 1 3.5 18.5 V16",
            )
            line(circle(12f, 12f, 3f))
        }
    },
    "window" to lazy {
        symbol("window") {
            line(roundRect(3.5f, 4.5f, 17f, 15f, 2f))
            line("M3.5 9 H20.5")
        }
    },
    "grid" to lazy {
        symbol("grid") {
            line(roundRect(4f, 4f, 6.5f, 6.5f, 1.5f) + roundRect(13.5f, 4f, 6.5f, 6.5f, 1.5f))
            line(roundRect(4f, 13.5f, 6.5f, 6.5f, 1.5f) + roundRect(13.5f, 13.5f, 6.5f, 6.5f, 1.5f))
        }
    },
    "mission-control" to lazy {
        symbol("mission-control") {
            line(roundRect(3.5f, 4f, 7f, 6f, 1.5f) + roundRect(13.5f, 4f, 7f, 6f, 1.5f))
            line(roundRect(3.5f, 13f, 17f, 7f, 1.5f))
        }
    },
    // system
    "escape" to lazy {
        symbol("escape") {
            line("M12.5 5 A7.5 7.5 0 1 1 5 12.5")
            line("M4 4 L11 11 M4 4 H8.5 M4 4 V8.5")
        }
    },
    "lock" to lazy {
        symbol("lock") {
            line(roundRect(5f, 10.5f, 14f, 10f, 2f))
            line("M8 10.5 V7.5 A4 4 0 0 1 16 7.5 V10.5 M12 14.5 V16.5")
        }
    },
    "sleep" to lazy { symbol("sleep") { line("M12 3.5 A6.5 6.5 0 0 0 20.5 12 A8.5 8.5 0 1 1 12 3.5 Z") } },
    "power" to lazy { DeckIcons.Power },
    "settings" to lazy { DeckIcons.Settings },
    "search" to lazy { DeckIcons.Search },
    "keyboard" to lazy {
        symbol("keyboard") {
            line(roundRect(3f, 6f, 18f, 12f, 2f))
            line(dots(listOf(6f to 9.5f, 10f to 9.5f, 14f to 9.5f, 18f to 9.5f, 6f to 12.5f, 10f to 12.5f, 14f to 12.5f, 18f to 12.5f)))
            line("M8.5 15.25 H15.5")
        }
    },
    "emoji" to lazy {
        symbol("emoji") {
            line(circle(12f, 12f, 8.5f))
            line(dots(listOf(9f to 10f, 15f to 10f)))
            line("M8.5 14 Q12 17.5 15.5 14")
        }
    },
    "fn" to lazy {
        symbol("fn") {
            line("M6.5 19 V9 A3.5 3.5 0 0 1 10 5.5 H10.5 M4.5 11 H9.5")
            line("M13 19 V11 M13 14.5 A3.5 3.5 0 0 1 20 14.5 V19")
        }
    },
    // web / files
    "globe" to lazy {
        symbol("globe") {
            line(circle(12f, 12f, 8.5f))
            line("M12 3.5 A4 8.5 0 0 1 12 20.5 A4 8.5 0 0 1 12 3.5 Z M3.5 12 H20.5")
        }
    },
    "back" to lazy { symbol("back") { line("M19.5 12 H4.5 M10.5 6 L4.5 12 L10.5 18") } },
    "forward" to lazy { symbol("forward") { line("M4.5 12 H19.5 M13.5 6 L19.5 12 L13.5 18") } },
    "reload" to lazy { DeckIcons.Refresh },
    "new-tab" to lazy {
        symbol("new-tab") {
            line(roundRect(3.5f, 4.5f, 17f, 15f, 2.5f))
            line("M12 8.5 V15.5 M8.5 12 H15.5")
        }
    },
    "close" to lazy { symbol("close") { line("M6 6 L18 18 M18 6 L6 18") } },
    "home" to lazy { DeckIcons.Home },
    "link" to lazy {
        symbol("link") {
            rotated(-45f) {
                line("M9.5 8 H7.5 A4 4 0 0 0 7.5 16 H9.5 M14.5 8 H16.5 A4 4 0 0 1 16.5 16 H14.5 M9 12 H15")
            }
        }
    },
    "folder" to lazy {
        symbol("folder") {
            line(
                "M3.5 18 V6.5 A1.5 1.5 0 0 1 5 5 H9.5 L11.5 7.5 H19 A1.5 1.5 0 0 1 20.5 9 V18 " +
                    "A1.5 1.5 0 0 1 19 19.5 H5 A1.5 1.5 0 0 1 3.5 18 Z",
            )
        }
    },
    "file" to lazy {
        symbol("file") {
            line(
                "M14 3.5 H7 A1.5 1.5 0 0 0 5.5 5 V19 A1.5 1.5 0 0 0 7 20.5 H17 A1.5 1.5 0 0 0 18.5 19 V8 Z " +
                    "M14 3.5 V8 H18.5",
            )
        }
    },
    "download" to lazy { DeckIcons.Download },
    // edit
    "copy" to lazy {
        symbol("copy") {
            line(roundRect(8.5f, 8.5f, 12f, 12f, 2f))
            line(BACK_SHEET)
        }
    },
    "paste" to lazy {
        symbol("paste") {
            line("M9 5 H7 A2 2 0 0 0 5 7 V18.5 A2 2 0 0 0 7 20.5 H17 A2 2 0 0 0 19 18.5 V7 A2 2 0 0 0 17 5 H15")
            line(roundRect(9f, 3.5f, 6f, 3f, 1f))
        }
    },
    "cut" to lazy {
        symbol("cut") {
            line(circle(7f, 17.5f, 2.5f) + circle(17f, 17.5f, 2.5f))
            line("M8.35 15.4 L16 3.5 M15.65 15.4 L8 3.5")
        }
    },
    "undo" to lazy { symbol("undo") { line("M9 13.5 L4.5 9 L9 4.5 M4.5 9 H14.5 A5 5 0 0 1 14.5 19 H11") } },
    "redo" to lazy { symbol("redo") { line("M15 13.5 L19.5 9 L15 4.5 M19.5 9 H9.5 A5 5 0 0 0 9.5 19 H13") } },
    "bold" to lazy {
        symbol("bold") {
            line("M6.5 4.5 H12 A3.75 3.75 0 0 1 12 12 H6.5 Z M6.5 12 H13 A4 4 0 0 1 13 20 H6.5 Z")
        }
    },
    "italic" to lazy { symbol("italic") { line("M10 4.5 H18 M6 19.5 H14 M14.5 4.5 L9.5 19.5") } },
    "underline" to lazy { symbol("underline") { line("M7 4.5 V11 A5 5 0 0 0 17 11 V4.5 M5.5 20 H18.5") } },
    "checklist" to lazy {
        symbol("checklist") {
            line(check(6.5f) + check(12.5f) + check(18.5f))
            line("M12.5 6.5 H20.5 M12.5 12.5 H20.5 M12.5 18.5 H20.5")
        }
    },
    "comment" to lazy {
        symbol("comment") {
            line(
                "M7.5 17 L4.5 20 V7 A2.5 2.5 0 0 1 7 4.5 H17.5 A2.5 2.5 0 0 1 20 7 V14.5 " +
                    "A2.5 2.5 0 0 1 17.5 17 Z",
            )
            line("M8.5 9 H16 M8.5 12.5 H13.5")
        }
    },
    "duplicate" to lazy {
        symbol("duplicate") {
            line(roundRect(8.5f, 8.5f, 12f, 12f, 2f))
            line(BACK_SHEET)
            line("M14.5 11.5 V17.5 M11.5 14.5 H17.5")
        }
    },
    // dev
    "terminal" to lazy {
        symbol("terminal") {
            line(roundRect(3f, 4.5f, 18f, 15f, 2f))
            line("M7 9.5 L9.5 12 L7 14.5 M12 14.5 H16.5")
        }
    },
    "code" to lazy { symbol("code") { line("M8 7 L3 12 L8 17 M16 7 L21 12 L16 17 M13.5 5 L10.5 19") } },
    "run" to lazy {
        symbol("run") {
            line(circle(12f, 12f, 8.5f))
            solid("M10.25 8.75 L15.25 12 L10.25 15.25 Z")
        }
    },
    "debug" to lazy {
        symbol("debug") {
            line("M7.5 12 A4.5 4.5 0 0 1 16.5 12 V15.5 A4.5 4.5 0 0 1 7.5 15.5 Z M12 13 V19")
            line("M9.5 8.26 A2.5 2.5 0 0 1 14.5 8.26 M10.2 6.5 L8.5 4 M13.8 6.5 L15.5 4")
            line("M7.5 13.5 H4.5 M16.5 13.5 H19.5 M7.5 17 L5 19.5 M16.5 17 L19 19.5")
        }
    },
    "split" to lazy {
        symbol("split") {
            line(roundRect(3.5f, 4.5f, 17f, 15f, 2f))
            line("M12 4.5 V19.5")
        }
    },
    "clear" to lazy {
        symbol("clear") {
            rotated(-45f) {
                line(roundRect(4f, 8.5f, 16f, 7f, 2f))
                line("M10 8.5 V15.5")
            }
        }
    },
    // comms
    "message" to lazy {
        symbol("message") { line("M7.75 19.36 A8.5 8.5 0 1 0 4.64 16.25 L3.5 20.5 Z") }
    },
    "mail" to lazy {
        symbol("mail") {
            line(roundRect(3f, 5.5f, 18f, 13f, 2f))
            line("M3.5 7.5 L12 13 L20.5 7.5")
        }
    },
    "camera" to lazy {
        symbol("camera") {
            line(CAMERA_BODY)
            line(circle(12f, 13f, 3.5f))
        }
    },
    "record" to lazy {
        symbol("record") {
            line(circle(12f, 12f, 8.5f))
            solid(circle(12f, 12f, 3.5f))
        }
    },
    "phone" to lazy { symbol("phone") { line(PHONE) } },
    // generic
    "star" to lazy { symbol("star") { line(star()) } },
    "heart" to lazy {
        symbol("heart") {
            line("M12 19.75 L4.69 11.8 A4.5 4.5 0 1 1 12 6.69 A4.5 4.5 0 1 1 19.31 11.8 Z")
        }
    },
    "bolt" to lazy { symbol("bolt") { line("M13 3.5 L5.5 13.5 H11.5 L10.5 20.5 L18.5 10.5 H12.5 Z") } },
    "bell" to lazy {
        symbol("bell") {
            line(BELL)
            line(BELL_CLAPPER)
        }
    },
    "text" to lazy { symbol("text") { line("M5.5 6.5 V4.5 H18.5 V6.5 M12 4.5 V19.5 M9.5 19.5 H14.5") } },
    "command" to lazy {
        symbol("command") {
            line(
                "M14.75 6.5 V17.5 A2.75 2.75 0 1 0 17.5 14.75 H6.5 A2.75 2.75 0 1 0 9.25 17.5 V6.5 " +
                    "A2.75 2.75 0 1 0 6.5 9.25 H17.5 A2.75 2.75 0 1 0 14.75 6.5",
            )
        }
    },
    // v1.4 live
    "cpu" to lazy {
        symbol("cpu") {
            line(roundRect(6f, 6f, 12f, 12f, 2f))
            line("M10 10 H14 V14 H10 Z")
            line(
                "M9.5 2.5 V6 M14.5 2.5 V6 M9.5 18 V21.5 M14.5 18 V21.5 " +
                    "M2.5 9.5 H6 M2.5 14.5 H6 M18 9.5 H21.5 M18 14.5 H21.5",
            )
        }
    },
    "memory" to lazy {
        symbol("memory") {
            line(roundRect(3f, 6.5f, 18f, 9.5f, 1.5f))
            line("M7.5 9.5 V13 M12 9.5 V13 M16.5 9.5 V13")
            line("M6.5 16 V19 M10 16 V19 M14 16 V19 M17.5 16 V19")
        }
    },
    "battery" to lazy {
        symbol("battery") {
            line(roundRect(2.5f, 7f, 16.5f, 10f, 2f))
            line("M21.5 10.5 V13.5")
            line("M6 10.5 V13.5 M9.5 10.5 V13.5")
        }
    },
    "battery-charging" to lazy {
        symbol("battery-charging") {
            line(roundRect(2.5f, 7f, 16.5f, 10f, 2f))
            line("M21.5 10.5 V13.5")
            line("M11.5 9 L9 12 H12 L9.5 15")
        }
    },
    "clock" to lazy {
        symbol("clock") {
            line(circle(12f, 12f, 8.5f))
            line("M12 7.5 V12 L15 14")
        }
    },
    "calendar" to lazy {
        symbol("calendar") {
            line(roundRect(3.5f, 5f, 17f, 15.5f, 2f))
            line("M3.5 10 H20.5 M8 3 V7 M16 3 V7")
        }
    },
    "timer" to lazy {
        symbol("timer") {
            line(circle(12f, 13.5f, 7.5f))
            line("M12 13.5 V10 M10 2.5 H14 M12 2.5 V6")
        }
    },
    "music" to lazy {
        symbol("music") {
            line("M9 17.5 V5.5 L19.5 3.5 V15.5")
            line(circle(6.5f, 17.5f, 2.5f))
            line(circle(17f, 15.5f, 2.5f))
        }
    },
    // v1.4 meeting
    "camera-off" to lazy {
        symbol("camera-off") {
            line(CAMERA_BODY)
            line(circle(12f, 13f, 3.5f))
            line(SLASH)
        }
    },
    "hand" to lazy {
        symbol("hand") {
            line("M7.5 13 V6.5 A1.5 1.5 0 0 1 10.5 6.5 V11 M10.5 11 V4.5 A1.5 1.5 0 0 1 13.5 4.5 V11")
            line("M13.5 11 V5.5 A1.5 1.5 0 0 1 16.5 5.5 V12 M16.5 12 V8.5 A1.5 1.5 0 0 1 19.5 8.5 V14.5")
            line(
                "M19.5 14.5 A6 6 0 0 1 13.5 20.5 H12.5 A6 6 0 0 1 7.9 18.3 L4.6 14.4 " +
                    "A1.5 1.5 0 0 1 6.9 12.5 L7.5 13.3",
            )
        }
    },
    "phone-off" to lazy {
        symbol("phone-off") {
            line(PHONE)
            line(SLASH)
        }
    },
    "bell-off" to lazy {
        symbol("bell-off") {
            line(BELL)
            line(BELL_CLAPPER)
            line(SLASH)
        }
    },
    "coffee" to lazy {
        symbol("coffee") {
            line("M5 8.5 H16.5 V14 A4.5 4.5 0 0 1 12 18.5 H9.5 A4.5 4.5 0 0 1 5 14 Z")
            line("M16.5 9.5 H18 A2.5 2.5 0 0 1 18 14.5 H16.5")
            line("M9 3 V5.5 M12.5 3 V5.5 M4.5 21 H17")
        }
    },
    // v1.4 input
    "clipboard" to lazy {
        symbol("clipboard") {
            line(CLIPBOARD_BOARD)
            line(roundRect(9f, 3f, 6f, 3.5f, 1f))
            line("M9 11.5 H15 M9 15.5 H13")
        }
    },
    "snippet" to lazy {
        symbol("snippet") {
            line("M8.5 4.5 H7.5 A2 2 0 0 0 5.5 6.5 V9.5 A2 2 0 0 1 3.5 11.5 V12.5 A2 2 0 0 1 5.5 14.5 V17.5 A2 2 0 0 0 7.5 19.5 H8.5")
            line("M15.5 4.5 H16.5 A2 2 0 0 1 18.5 6.5 V9.5 A2 2 0 0 0 20.5 11.5 V12.5 A2 2 0 0 0 18.5 14.5 V17.5 A2 2 0 0 1 16.5 19.5 H15.5")
            line("M9.5 12 H14.5")
        }
    },
    "trackpad" to lazy {
        symbol("trackpad") {
            line(roundRect(3.5f, 4.5f, 17f, 15f, 2f))
            line("M3.5 15 H20.5 M12 15 V19.5")
        }
    },
    "mouse" to lazy {
        symbol("mouse") {
            line(roundRect(6.5f, 3f, 11f, 18f, 5.5f))
            line("M12 7 V10.5")
        }
    },
    // v1.4 deck
    "folder-open" to lazy {
        symbol("folder-open") {
            line("M3.5 18 V6.5 A1.5 1.5 0 0 1 5 5 H9.5 L11.5 7.5 H17 A1.5 1.5 0 0 1 18.5 9 V10.5")
            line("M3.5 18 L6 11.6 A1.5 1.5 0 0 1 7.4 10.5 H19.6 A1 1 0 0 1 20.5 11.8 L18.4 18.5 A1.5 1.5 0 0 1 17 19.5 H5 A1.5 1.5 0 0 1 3.5 18 Z")
        }
    },
    "profile" to lazy {
        symbol("profile") {
            line(circle(12f, 8f, 4f))
            line("M4.5 20.5 A7.5 7.5 0 0 1 19.5 20.5")
        }
    },
    "qr-code" to lazy {
        symbol("qr-code") {
            line(roundRect(3.5f, 3.5f, 6.5f, 6.5f, 1f))
            line(roundRect(14f, 3.5f, 6.5f, 6.5f, 1f))
            line(roundRect(3.5f, 14f, 6.5f, 6.5f, 1f))
            line("M14 14 H17 V17 H14 Z M20.5 14 V17 M17 20.5 H20.5")
            line(dots(listOf(14f to 20.5f)))
        }
    },
    "layers" to lazy {
        symbol("layers") {
            line("M12 3.5 L3.5 7.75 L12 12 L20.5 7.75 Z")
            line("M3.5 12 L12 16.25 L20.5 12 M3.5 16.25 L12 20.5 L20.5 16.25")
        }
    },
    "share" to lazy {
        symbol("share") {
            line(circle(17.5f, 5.5f, 2.5f))
            line(circle(6.5f, 12f, 2.5f))
            line(circle(17.5f, 18.5f, 2.5f))
            line("M8.7 13.3 L15.3 17.2 M15.3 6.8 L8.7 10.7")
        }
    },
    "import" to lazy {
        symbol("import") {
            line("M12 3.5 V14.5 M7.5 10 L12 14.5 L16.5 10")
            line(TRAY)
        }
    },
    "export" to lazy {
        symbol("export") {
            line("M12 14.5 V3.5 M7.5 8 L12 3.5 L16.5 8")
            line(TRAY)
        }
    },
)

// Shared parts, so related icons (volume family, copy / duplicate…) stay pixel-identical.
private const val CAMERA_BODY =
    "M3.5 8.5 A2 2 0 0 1 5.5 6.5 H8 L9.5 4.5 H14.5 L16 6.5 H18.5 A2 2 0 0 1 20.5 8.5 V17.5 " +
        "A2 2 0 0 1 18.5 19.5 H5.5 A2 2 0 0 1 3.5 17.5 Z"
private const val PHONE =
    "M5.5 4 H9 L10.5 8 L8.5 9.5 A10.77 10.77 0 0 0 14.5 15.5 L16 13.5 L20 15 V18.5 " +
        "A1.5 1.5 0 0 1 18.5 20 A14.5 14.5 0 0 1 4 5.5 A1.5 1.5 0 0 1 5.5 4 Z"
private const val BELL = "M6 16.5 V11 A6 6 0 0 1 18 11 V16.5 L19.5 18 H4.5 Z M12 3.5 V5"
private const val BELL_CLAPPER = "M10.25 20.5 A2 2 0 0 0 13.75 20.5"
/** The "off" stroke shared by mic-off style icons (camera-off, phone-off, bell-off). */
private const val SLASH = "M4 4 L20 20"
private const val CLIPBOARD_BOARD =
    "M9 4.5 H7 A2 2 0 0 0 5 6.5 V19.5 A2 2 0 0 0 7 21.5 H17 A2 2 0 0 0 19 19.5 V6.5 A2 2 0 0 0 17 4.5 H15"
private const val TRAY = "M4 14.5 V18.5 A2 2 0 0 0 6 20.5 H18 A2 2 0 0 0 20 18.5 V14.5"
private const val SPEAKER = "M3 9.5 H6 L10.5 5.5 V18.5 L6 14.5 H3 Z"
private const val MIC =
    "M9 6.5 A3 3 0 0 1 15 6.5 V11 A3 3 0 0 1 9 11 Z M5.5 11 A6.5 6.5 0 0 0 18.5 11 M12 17.5 V20.5 M9 20.5 H15"
private const val BACK_SHEET =
    "M15.5 8.5 V5.5 A2 2 0 0 0 13.5 3.5 H5.5 A2 2 0 0 0 3.5 5.5 V13.5 A2 2 0 0 0 5.5 15.5 H8.5"

private fun symbol(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()

/** A 2px round-capped line. */
private fun ImageVector.Builder.line(pathData: String) {
    addPath(
        pathData = addPathNodes(pathData),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = STROKE,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    )
}

/** A solid shape; also stroked so its corners round off exactly like the line icons. */
private fun ImageVector.Builder.solid(pathData: String) {
    addPath(
        pathData = addPathNodes(pathData),
        fill = SolidColor(Color.Black),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = STROKE,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    )
}

/** Draws [block] rotated about the grid centre (diagonal motifs like the link and eraser). */
private fun ImageVector.Builder.rotated(degrees: Float, block: ImageVector.Builder.() -> Unit) {
    addGroup(rotate = degrees, pivotX = CENTER, pivotY = CENTER)
    block()
    clearGroup()
}

private fun roundRect(x: Float, y: Float, w: Float, h: Float, r: Float): String {
    val right = x + w
    val bottom = y + h
    return "M${n(x + r)} ${n(y)} H${n(right - r)} A${n(r)} ${n(r)} 0 0 1 ${n(right)} ${n(y + r)} " +
        "V${n(bottom - r)} A${n(r)} ${n(r)} 0 0 1 ${n(right - r)} ${n(bottom)} " +
        "H${n(x + r)} A${n(r)} ${n(r)} 0 0 1 ${n(x)} ${n(bottom - r)} " +
        "V${n(y + r)} A${n(r)} ${n(r)} 0 0 1 ${n(x + r)} ${n(y)} Z "
}

private fun circle(cx: Float, cy: Float, r: Float): String =
    "M${n(cx - r)} ${n(cy)} A${n(r)} ${n(r)} 0 1 0 ${n(cx + r)} ${n(cy)} " +
        "A${n(r)} ${n(r)} 0 1 0 ${n(cx - r)} ${n(cy)} Z "

/** Round dots: a hair-length line whose round caps make a 2px disc. */
private fun dots(points: List<Pair<Float, Float>>): String =
    points.joinToString(" ") { (x, y) -> "M${n(x)} ${n(y)} L${n(x + DOT)} ${n(y)}" }

/** Eight sun rays between two radii around the centre. */
private fun rays(inner: Float, outer: Float): String = (0 until 8).joinToString(" ") { i ->
    val angle = i * 45.0 * PI / HALF_TURN_DEGREES
    val c = cos(angle).toFloat()
    val s = sin(angle).toFloat()
    "M${n(CENTER + inner * c)} ${n(CENTER + inner * s)} L${n(CENTER + outer * c)} ${n(CENTER + outer * s)}"
}

/** A small check mark whose visual centre sits on row [y]. */
private fun check(y: Float): String = "M3.5 ${n(y)} L5.5 ${n(y + 1.5f)} L9 ${n(y - 2f)} "

/** Five-pointed star, outer radius 9, centred optically (its bounding box, not its centroid). */
private fun star(): String {
    val outer = 9.0
    val inner = 4.2
    val cy = 12.85 // puts the bounding box (top point to lower tips) on the grid centre
    val points = (0 until 10).map { i ->
        val r = if (i % 2 == 0) outer else inner
        val a = (-90.0 + i * 36.0) * PI / HALF_TURN_DEGREES
        (CENTER + r * cos(a)).toFloat() to (cy + r * sin(a)).toFloat()
    }
    return points.mapIndexed { i, (x, y) -> "${if (i == 0) "M" else "L"}${n(x)} ${n(y)}" }.joinToString(" ") + " Z"
}

private fun n(value: Float): String = formatPathNumber(value)

/**
 * Two decimals, rounded half-up, `.` separator: byte-for-byte the old Android
 * `String.format(Locale.US, "%.2f", value)`, so icon geometry is unchanged. A float times 100 is exact
 * in a double, so this rounds the exact value, which is what Java does; checked against Java for every
 * float in ±64 (`DeckSymbolsFormatJavaParityTest`). Negative zero keeps its sign, like Java (`-0.00`).
 */
internal fun formatPathNumber(value: Float): String {
    val hundredths = floor(abs(value.toDouble()) * HUNDRED + HALF).toLong()
    val sign = if (value.toRawBits() < 0) "-" else ""
    return "$sign${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}"
}

private const val HUNDRED = 100.0
private const val HALF = 0.5
private const val HALF_TURN_DEGREES = 180.0

private const val STROKE = 2f
private const val CENTER = 12f
private const val DOT = 0.01f

/** Review sheet: every symbol with its name. The catalog has the same grid in context. */
@Preview(widthDp = 720, heightDp = 1120)
@Composable
private fun DeckSymbolsPreview() {
    DeckTheme {
        val colors = DeckTheme.colors
        val spacing = DeckTheme.spacing
        val tint = ColorFilter.tint(colors.textPrimary)
        val caption = DeckTheme.typography.caption.copy(color = colors.textSecondary, textAlign = TextAlign.Center)
        FlowRow(
            modifier = Modifier.background(colors.background).padding(spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            DECK_SYMBOL_NAMES.forEach { name ->
                Column(Modifier.width(DeckTheme.sizes.swatchCell), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        painter = rememberVectorPainter(checkNotNull(deckSymbol(name))),
                        contentDescription = name,
                        colorFilter = tint,
                        modifier = Modifier.size(DeckTheme.sizes.swatchIcon),
                    )
                    BasicText(name, style = caption, maxLines = 1)
                }
            }
        }
    }
}
