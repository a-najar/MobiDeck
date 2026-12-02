package dev.youdroid.mobideck.desktop.server.actions

import dev.youdroid.mobideck.desktop.server.actions.ResponsibleApp.ProcessInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.fail

// Ports of desktop-companion/src/responsible-app.test.ts and the step-model cases of
// multi-step.test.ts ("reading a key").
class ResponsibleAppAndStepsTest {
    @Test
    fun `extracts the bundle name of an app executable`() {
        assertEquals("Android Studio", ResponsibleApp.appNameFromExecutable("/Applications/Android Studio.app/Contents/MacOS/studio"))
        assertEquals("Terminal", ResponsibleApp.appNameFromExecutable("/System/Applications/Utilities/Terminal.app/Contents/MacOS/Terminal"))
        assertEquals("MobiDeck", ResponsibleApp.appNameFromExecutable("/Applications/MobiDeck.app/Contents/MacOS/MobiDeck"))
    }

    @Test
    fun `uses the outermost bundle for nested helper apps`() {
        val helper = "/Applications/Visual Studio Code.app/Contents/Frameworks/Code Helper (Plugin).app/Contents/MacOS/Code Helper (Plugin)"
        assertEquals("Visual Studio Code", ResponsibleApp.appNameFromExecutable(helper))
    }

    @Test
    fun `ignores non-app executables and bundle files outside Contents MacOS`() {
        assertNull(ResponsibleApp.appNameFromExecutable("/bin/zsh"))
        assertNull(ResponsibleApp.appNameFromExecutable("/opt/homebrew/bin/node"))
        assertNull(ResponsibleApp.appNameFromExecutable("/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home/bin/java"))
        assertNull(ResponsibleApp.appNameFromExecutable("-zsh"))
    }

    private fun table(rows: Map<Long, ProcessInfo>): (Long) -> ProcessInfo? = { rows[it] }

    @Test
    fun `walks java to zsh to the IDE`() {
        val lookup = table(
            mapOf(
                500L to ProcessInfo(400, "/bin/zsh"),
                400L to ProcessInfo(300, "/Applications/Android Studio.app/Contents/MacOS/studio"),
                300L to ProcessInfo(1, "/sbin/launchd"),
            ),
        )
        assertEquals("Android Studio", ResponsibleApp.find("/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java", 500, lookup))
    }

    @Test
    fun `prefers our own bundle when running as the packaged app`() {
        assertEquals("MobiDeck", ResponsibleApp.find("/Applications/MobiDeck.app/Contents/MacOS/MobiDeck", 500) { fail("no walk needed") })
    }

    @Test
    fun `returns null when no ancestor is an app or a pid vanishes or loops`() {
        assertNull(ResponsibleApp.find("/usr/bin/java", 500, table(mapOf(500L to ProcessInfo(400, "/bin/zsh"), 400L to ProcessInfo(1, "/usr/sbin/sshd")))))
        assertNull(ResponsibleApp.find("/usr/bin/java", 500, table(mapOf(500L to ProcessInfo(400, "/bin/zsh")))))
        assertNull(ResponsibleApp.find("/usr/bin/java", 500, table(mapOf(500L to ProcessInfo(500, "/bin/zsh")))))
    }

    // ---- multi-step: reading a key ----

    private val copy = Action.Hotkey(listOf("cmd", "c"))
    private val paste = Action.Hotkey(listOf("cmd", "v"))

    @Test
    fun `a multi lists its steps, a plain action is one step, nothing is no steps`() {
        assertEquals(
            MultiStep.KeySteps(listOf(copy, Action.Delay(5), paste), 40),
            MultiStep.stepsOf(Action.Multi(listOf(copy, Action.Delay(5), paste), 40), Platform.Mac),
        )
        assertEquals(MultiStep.KeySteps(listOf(copy), 100), MultiStep.stepsOf(copy, Platform.Mac))
        assertEquals(MultiStep.KeySteps(emptyList(), 100), MultiStep.stepsOf(null, Platform.Mac))
    }

    @Test
    fun `a platform variant shows this computer's side only`() {
        val variant = Action.PlatformVariant(mac = Action.Multi(listOf(copy, paste), 0), windows = Action.Text("x"))
        assertEquals(2, MultiStep.stepsOf(variant, Platform.Mac).steps.size)
        assertEquals(listOf<Action>(Action.Text("x")), MultiStep.stepsOf(variant, Platform.Windows).steps)
        assertEquals(emptyList(), MultiStep.stepsOf(Action.PlatformVariant(windows = copy), Platform.Mac).steps)
    }

    @Test
    fun `mergeForPlatform keeps the other platform's side`() {
        val variant = Action.PlatformVariant(mac = copy, windows = Action.Text("x"))
        assertEquals(Action.PlatformVariant(mac = paste, windows = Action.Text("x")), MultiStep.mergeForPlatform(variant, paste, Platform.Mac))
        assertEquals(Action.PlatformVariant(mac = paste), MultiStep.mergeForPlatform(variant, Action.PlatformVariant(mac = paste), Platform.Mac))
        assertEquals(paste, MultiStep.mergeForPlatform(copy, paste, Platform.Mac))
        assertEquals(paste, MultiStep.mergeForPlatform(null, paste, Platform.Windows))
    }
}
