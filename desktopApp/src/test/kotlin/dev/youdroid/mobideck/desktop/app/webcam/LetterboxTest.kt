package dev.youdroid.mobideck.desktop.app.webcam

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class LetterboxTest {
    @Test
    fun `same aspect fills the window`() {
        assertEquals(Letterbox(IntOffset(0, 0), IntSize(1280, 720)), letterbox(IntSize(640, 360), IntSize(1280, 720)))
    }

    @Test
    fun `a portrait frame gets bars left and right`() {
        assertEquals(Letterbox(IntOffset(437, 0), IntSize(405, 720)), letterbox(IntSize(720, 1280), IntSize(1280, 720)))
    }

    @Test
    fun `a wide frame in a tall window gets bars top and bottom`() {
        assertEquals(Letterbox(IntOffset(0, 150), IntSize(400, 225)), letterbox(IntSize(1280, 720), IntSize(400, 525)))
    }

    @Test
    fun `empty sizes draw nothing`() {
        assertEquals(IntSize.Zero, letterbox(IntSize(0, 0), IntSize(100, 100)).size)
        assertEquals(IntSize.Zero, letterbox(IntSize(10, 10), IntSize(0, 100)).size)
    }
}
