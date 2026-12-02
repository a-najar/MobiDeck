package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.ServerConfig
import kotlin.test.Test
import kotlin.test.assertEquals

class AppLaunchOptionsTest {
    private fun options(vararg pairs: Pair<String, String>) = AppLaunchOptions.from { key -> pairs.toMap()[key] }

    @Test
    fun `defaults to the dev port and real actions`() {
        assertEquals(AppLaunchOptions(ServerConfig.DEV_PORT, dryRun = false), options())
    }

    @Test
    fun `reads MOBIDECK_PORT and MOBIDECK_DRY_RUN`() {
        assertEquals(AppLaunchOptions(7799, dryRun = true), options("MOBIDECK_PORT" to "7799", "MOBIDECK_DRY_RUN" to "1"))
    }

    @Test
    fun `ignores an invalid port and any dry-run value but 1`() {
        for (port in listOf("", "abc", "0", "70000")) {
            assertEquals(AppLaunchOptions(ServerConfig.DEV_PORT, dryRun = false), options("MOBIDECK_PORT" to port, "MOBIDECK_DRY_RUN" to "yes"), port)
        }
    }
}
