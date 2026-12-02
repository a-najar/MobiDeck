package dev.youdroid.mobideck

import kotlin.test.Test
import kotlin.test.assertEquals

class SystemBarsTest {
    @Test
    fun swiftObserverSeesTheRequestsIosDisplayControlMakes() {
        val seen = mutableListOf<Boolean>()
        val observation = observeSystemBars { seen += it }

        val request = iosSystemBars.requestHidden()
        request.release()
        observation.cancel()

        assertEquals(listOf(false, true, false), seen)
    }
}
