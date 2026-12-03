package dev.youdroid.mobideck.designsystem.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * MobiDeck's own line-icon set (24×24 grid, 2px round strokes). We don't depend on
 * `material-icons-*`. Icons are monochrome and get their colour from `DeckIcon`'s tint;
 * the black stroke below is only a placeholder that the tint replaces.
 *
 * To add one: draw it on a 24×24 grid with 2px strokes and ~3px padding, add it here
 * via [strokeIcon], and show it in the catalog.
 */
object DeckIcons {
    val Home: ImageVector by lazy {
        strokeIcon("Home", "M3 11 L12 3.5 L21 11 M5.5 9 V20.5 H18.5 V9 M10 20.5 V14.5 H14 V20.5")
    }
    val Library: ImageVector by lazy {
        strokeIcon("Library", "M4 4 H10 V10 H4 Z M14 4 H20 V10 H14 Z M4 14 H10 V20 H4 Z M14 14 H20 V20 H14 Z")
    }
    val Search: ImageVector by lazy {
        strokeIcon("Search", "M3.5 10.5 A7 7 0 1 0 17.5 10.5 A7 7 0 1 0 3.5 10.5 Z M15.5 15.5 L20.5 20.5")
    }
    val Settings: ImageVector by lazy {
        strokeIcon(
            "Settings",
            "M4 6 H6 M10 6 H20 M6 6 A2 2 0 1 0 10 6 A2 2 0 1 0 6 6 " +
                "M4 12 H14 M18 12 H20 M14 12 A2 2 0 1 0 18 12 A2 2 0 1 0 14 12 " +
                "M4 18 H8 M12 18 H20 M8 18 A2 2 0 1 0 12 18 A2 2 0 1 0 8 18",
        )
    }
    val Power: ImageVector by lazy {
        strokeIcon("Power", "M12 3 V11 M7.05 8.05 A7 7 0 1 0 16.95 8.05")
    }
    val Download: ImageVector by lazy {
        strokeIcon("Download", "M12 4 V15 M7 10 L12 15 L17 10 M5 20 H19")
    }
    val Computer: ImageVector by lazy {
        strokeIcon("Computer", "M3 5 H21 V16 H3 Z M9 20 H15 M12 16 V20")
    }
    val Refresh: ImageVector by lazy {
        strokeIcon("Refresh", "M20 12 A8 8 0 1 1 17.66 6.34 M20 3.5 V8.5 H15")
    }
    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight", "M9 5 L16 12 L9 19")
    }
    /** An open disclosure (desktop: "Use in Zoom/Meet with OBS"). */
    val ChevronDown: ImageVector by lazy {
        strokeIcon("ChevronDown", "M5 9 L12 16 L19 9")
    }
    /** Add (the rail's "+ computer"). */
    val Plus: ImageVector by lazy {
        strokeIcon("Plus", "M12 5 V19 M5 12 H19")
    }
}

private fun strokeIcon(name: String, pathData: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(pathData),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()
