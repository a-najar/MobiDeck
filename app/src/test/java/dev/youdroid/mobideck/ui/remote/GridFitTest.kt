package dev.youdroid.mobideck.ui.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class GridFitTest {
    @Test fun `landscape keeps the deck as designed`() =
        assertEquals(GridShape(5, 3), bestGrid(5, 3, width = 860f, height = 360f, gap = 8f))

    @Test fun `portrait reflows 5x3 to 3x5`() =
        assertEquals(GridShape(3, 5), bestGrid(5, 3, width = 400f, height = 760f, gap = 8f))

    @Test fun `near-square areas do not flip`() =
        assertEquals(GridShape(4, 3), bestGrid(4, 3, width = 500f, height = 480f, gap = 8f))

    @Test fun `square decks never change`() =
        assertEquals(GridShape(3, 3), bestGrid(3, 3, width = 300f, height = 900f, gap = 8f))
}
