package dev.youdroid.mobideck.ui.remote

import kotlin.math.min

/** How many columns and rows the deck is drawn with on this screen. */
internal data class GridShape(val columns: Int, val rows: Int)

/**
 * The deck's own shape, or the same slots transposed (5×3 → 3×5), whichever gives larger keys in
 * a [width]×[height] area (any unit, [gap] in the same unit). Ties keep the deck's own shape, so
 * a landscape phone always shows the layout exactly as designed on the computer.
 *
 * Key size follows the grid's rules: square-ish keys, at most [maxAspect] wider than tall (or
 * taller than wide).
 */
internal fun bestGrid(columns: Int, rows: Int, width: Float, height: Float, gap: Float, maxAspect: Float = 1.25f): GridShape {
    val own = GridShape(columns, rows)
    if (columns == rows || columns <= 0 || rows <= 0) return own
    val flipped = GridShape(rows, columns)
    return if (keyArea(flipped, width, height, gap, maxAspect) > keyArea(own, width, height, gap, maxAspect) * MIN_GAIN) flipped else own
}

private fun keyArea(shape: GridShape, width: Float, height: Float, gap: Float, maxAspect: Float): Float {
    val cellW = (width - gap * (shape.columns - 1)) / shape.columns
    val cellH = (height - gap * (shape.rows - 1)) / shape.rows
    if (cellW <= 0f || cellH <= 0f) return 0f
    val keyH = min(cellH, cellW * maxAspect)
    val keyW = min(cellW, keyH * maxAspect)
    return keyW * keyH
}

/** Only reflow for a clear win (10 % bigger keys), so near-square screens don't flip-flop. */
private const val MIN_GAIN = 1.1f
