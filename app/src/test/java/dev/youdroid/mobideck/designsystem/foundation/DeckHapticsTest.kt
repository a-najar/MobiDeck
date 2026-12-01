package dev.youdroid.mobideck.designsystem.foundation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckHapticsTest {
    @Test fun `crossing a detent ticks, moving within one does not`() {
        assertTrue(crossesDetent(0.04f, 0.06f, 0.05f))
        assertTrue(crossesDetent(0.06f, 0.04f, 0.05f)) // both directions
        assertFalse(crossesDetent(0.06f, 0.09f, 0.05f))
    }

    @Test fun `float noise on an exact detent does not double-tick`() {
        assertFalse(crossesDetent(0.15f, 0.1500001f, 0.05f))
        assertTrue(crossesDetent(0.1f, 0.2f, 0.05f))
    }

    @Test fun `zero detent never ticks`() = assertFalse(crossesDetent(0f, 1f, 0f))
}
