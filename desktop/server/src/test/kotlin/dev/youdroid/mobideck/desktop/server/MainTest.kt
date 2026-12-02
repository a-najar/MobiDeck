package dev.youdroid.mobideck.desktop.server

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MainTest {
    @Test
    fun `start defaults to the dev port and accepts --port`() {
        assertEquals(CliCommand.Start(ServerConfig.DEV_PORT), parseCli(listOf("start")))
        assertEquals(CliCommand.Start(7799), parseCli(listOf("start", "--port", "7799")))
    }

    @Test
    fun `bad arguments print usage with an error`() {
        assertEquals(CliCommand.Usage(), parseCli(emptyList()))
        assertEquals(CliCommand.Usage(), parseCli(listOf("--help")))
        assertIs<CliCommand.Usage>(parseCli(listOf("stop"))).also { assertEquals(true, it.error?.contains("stop")) }
        for (args in listOf(listOf("start", "--port"), listOf("start", "--port", "0"), listOf("start", "--port", "70000"), listOf("start", "--verbose"))) {
            assertIs<CliCommand.Usage>(parseCli(args), args.toString()).also { assertEquals(true, it.error != null, args.toString()) }
        }
    }

    @Test
    fun `home is MOBIDECK_HOME, else dot-mobideck in the user home`() {
        assertEquals(Paths.get("/tmp/md"), ServerConfig.defaultHome(env = { if (it == "MOBIDECK_HOME") "/tmp/md" else null }, userHome = "/Users/x"))
        assertEquals(Paths.get("/Users/x/.mobideck"), ServerConfig.defaultHome(env = { null }, userHome = "/Users/x"))
        assertEquals(Paths.get("/Users/x/.mobideck"), ServerConfig.defaultHome(env = { " " }, userHome = "/Users/x"))
    }

    @Test
    fun `platform follows os name - Linux is unsupported`() {
        assertEquals(Platform.Mac, Platform.current("Mac OS X"))
        assertEquals(Platform.Windows, Platform.current("Windows 11"))
        assertEquals(Platform.Unsupported, Platform.current("Linux"))
    }
}
