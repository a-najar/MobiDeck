package dev.youdroid.mobideck.data.storage

import kotlin.test.Test
import kotlin.test.assertEquals

class FreshInstallGuardTest {

    private val marker = InMemoryKeyValueStore()
    private var wipes = 0

    @Test
    fun `the first launch after an install wipes once`() {
        wipeOnFreshInstall(marker) { wipes++ }

        assertEquals(1, wipes)
    }

    @Test
    fun `later launches keep the stored secrets`() {
        wipeOnFreshInstall(marker) { wipes++ }
        wipeOnFreshInstall(marker) { wipes++ }
        wipeOnFreshInstall(marker) { wipes++ }

        assertEquals(1, wipes)
    }
}
