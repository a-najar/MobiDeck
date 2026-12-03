package dev.youdroid.mobideck.desktop.server.follow

import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.fakes.FakeFrontmostApp
import dev.youdroid.mobideck.protocol.ServerMessage
import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/** Port of desktop-companion/src/follow/service.test.ts (service, pageForApp and the shared hub). */
class FollowAppServiceTest {
    private val safari = FrontmostAppInfo("Safari", "com.apple.Safari", "/Applications/Safari.app")
    private val code = FrontmostAppInfo("Code", "com.microsoft.VSCode", "/Applications/Visual Studio Code.app")
    private val notes = FrontmostAppInfo("Notes", "com.apple.Notes")
    private val chromeWin = FrontmostAppInfo("Google Chrome", path = "C:\\Program Files\\Google\\Chrome\\chrome.exe", exe = "chrome")

    private val mapped = """{"apps":[{"match":"safari","page":"browser"},{"match":"com.microsoft.vscode","page":"code"},{"match":"chrome.exe","page":"tools"}]"""

    private fun profile(followApps: String? = null): ProfileConfig {
        val block = followApps?.let { ""","followApps":$it""" }.orEmpty()
        val json = """{"name":"Follow","columns":3,"rows":2,"pages":[
            {"id":"main","name":"Main","keys":[{"id":"f","slot":0,"label":"Folder","folder":"tools"}]},
            {"id":"browser","name":"Browser","keys":[]},
            {"id":"code","name":"Code","keys":[]},
            {"id":"tools","name":"Tools","hidden":true,"keys":[{"id":"b","slot":0,"label":"Back","back":true}]}]$block}"""
        val result = validateProfileConfig(Json.parseToJsonElement(json))
        return assertIs<ConfigResult.Ok>(result, result.toString()).config
    }

    private fun mappedWith(extra: String) = "$mapped,$extra}"

    private class Setup(config: ProfileConfig) {
        val frontmost = FakeFrontmostApp()
        val service = FollowAppService(frontmost)
        val hints = mutableListOf<ServerMessage.ShowPage>()

        init {
            service.subscribe { hints += it }
            service.setProfile(config)
        }
    }

    // --- pageForApp -------------------------------------------------------------------------------

    @Test
    fun `pageForApp matches by name, bundle id or exe, case-insensitively, first entry wins`() {
        val config = followAppsOf(profile(mappedWith(""""defaultPage":"main"""")))
        assertEquals("browser", pageForApp(config, safari))
        assertEquals("code", pageForApp(config, code))
        assertEquals("tools", pageForApp(config, chromeWin), "hidden pages are valid targets")
        val both = followAppsOf(profile("""{"apps":[{"match":"Safari","page":"browser"},{"match":"com.apple.safari","page":"code"}]}"""))
        assertEquals("browser", pageForApp(both, safari))
    }

    @Test
    fun `pageForApp falls back to defaultPage, or nothing`() {
        assertEquals("main", pageForApp(followAppsOf(profile(mappedWith(""""defaultPage":"main""""))), notes))
        assertNull(pageForApp(followAppsOf(profile("$mapped}")), notes))
        assertNull(pageForApp(null, safari))
        assertNull(pageForApp(followAppsOf(profile(mappedWith(""""enabled":false"""))), safari))
    }

    // --- config (follow/config.ts) ----------------------------------------------------------------

    @Test
    fun `followApps validation - pages must exist, matches are unique and bounded`() {
        fun errors(block: String): List<String> {
            val result = validateProfileConfig(Json.parseToJsonElement("""{"name":"P","columns":1,"rows":1,"pages":[{"id":"p","name":"P","keys":[]}],"followApps":$block}"""))
            return (result as? ConfigResult.Invalid)?.errors?.map { it.path }.orEmpty()
        }
        assertEquals(emptyList(), errors("""{"apps":[{"match":"Safari","page":"p"}],"defaultPage":"p","enabled":true,"later":1}"""))
        assertEquals(listOf("followApps"), errors("[]"))
        assertEquals(listOf("followApps.enabled"), errors("""{"enabled":"yes"}"""))
        assertEquals(listOf("followApps.apps"), errors("""{"apps":{}}"""))
        assertEquals(listOf("followApps.apps[0].page"), errors("""{"apps":[{"match":"Safari","page":"gone"}]}"""))
        assertEquals(listOf("followApps.apps[0].match"), errors("""{"apps":[{"match":" ","page":"p"}]}"""))
        assertEquals(listOf("followApps.apps[1].match"), errors("""{"apps":[{"match":"Safari","page":"p"},{"match":"SAFARI","page":"p"}]}"""))
        assertEquals(listOf("followApps.apps[0]"), errors("""{"apps":["Safari"]}"""))
        assertEquals(listOf("followApps.defaultPage"), errors("""{"defaultPage":"gone"}"""))
        val many = (0..FollowLimits.MAX_APPS).joinToString(",", "[", "]") { """{"match":"a$it","page":"p"}""" }
        assertEquals(listOf("followApps.apps"), errors("""{"apps":$many}"""))
    }

    // --- service ----------------------------------------------------------------------------------

    @Test
    fun `watches only while held, and emits showPage for mapped apps`() {
        val s = Setup(profile("$mapped}"))
        assertFalse(s.frontmost.watching, "no phone, no watcher")
        s.service.hold("phones", true)
        assertTrue(s.frontmost.watching)
        s.frontmost.emit(safari)
        assertEquals(listOf(ServerMessage.ShowPage("browser", "app", "Safari")), s.hints)
        s.service.hold("phones", false)
        assertFalse(s.frontmost.watching)
        s.service.close()
    }

    @Test
    fun `never repeats the same hint, and stays put for unmapped apps`() {
        val s = Setup(profile("$mapped}"))
        s.service.hold("phones", true)
        s.frontmost.emit(safari)
        s.frontmost.emit(notes) // unmapped, no default: nothing
        s.frontmost.emit(safari) // same page as the last hint: nothing
        s.frontmost.emit(code)
        s.frontmost.emit(safari)
        assertEquals(listOf("browser", "code", "browser"), s.hints.map { it.pageId })
        s.service.close()
    }

    @Test
    fun `defaultPage catches every other app`() {
        val s = Setup(profile(mappedWith(""""defaultPage":"main"""")))
        s.service.hold("phones", true)
        s.frontmost.emit(safari)
        s.frontmost.emit(notes)
        s.frontmost.emit(FrontmostAppInfo("Mail")) // also main: no repeat
        assertEquals(listOf("browser", "main"), s.hints.map { it.pageId })
        s.service.close()
    }

    @Test
    fun `does not watch when disabled or when there is nothing to map`() {
        for (block in listOf(mappedWith(""""enabled":false"""), """{"apps":[]}""", null)) {
            val s = Setup(profile(block))
            s.service.hold("phones", true)
            assertFalse(s.frontmost.watching, block)
            s.service.close()
        }
    }

    @Test
    fun `follows profile changes - enabling starts the watcher, disabling stops it`() {
        val s = Setup(profile(mappedWith(""""enabled":false""")))
        s.service.hold("phones", true)
        assertFalse(s.frontmost.watching)
        s.service.setProfile(profile("$mapped}"))
        assertTrue(s.frontmost.watching)
        s.frontmost.emit(code)
        s.service.setProfile(profile(mappedWith(""""enabled":false""")))
        assertFalse(s.frontmost.watching)
        assertEquals(listOf("code"), s.hints.map { it.pageId })
        s.service.close()
    }

    @Test
    fun `forgets the last hint when the last phone leaves`() {
        val s = Setup(profile("$mapped}"))
        s.service.hold("phones", true)
        s.frontmost.emit(safari)
        s.service.hold("phones", false)
        s.service.hold("phones", true)
        s.frontmost.emit(safari)
        assertEquals(listOf("browser", "browser"), s.hints.map { it.pageId })
        s.service.close()
    }

    @Test
    fun `clips the app name to 64 chars and leaves out an empty one`() {
        val s = Setup(profile("""{"apps":[{"match":"com.example.long","page":"code"},{"match":"com.example.blank","page":"browser"}]}"""))
        s.service.hold("phones", true)
        s.frontmost.emit(FrontmostAppInfo("x".repeat(80), "com.example.long"))
        s.frontmost.emit(FrontmostAppInfo("  ", "com.example.blank"))
        assertEquals("x".repeat(64), s.hints[0].app)
        assertNull(s.hints[1].app)
        assertFalse("\"app\":" in dev.youdroid.mobideck.protocol.RemoteProtocol.encode(s.hints[1]))
        assertEquals("ab", FollowAppService.clip("ab\uD83D\uDE00", 3), "never half a surrogate pair")
        s.service.close()
    }

    @Test
    fun `unsubscribe and close stop delivery`() {
        val frontmost = FakeFrontmostApp()
        val service = FollowAppService(frontmost)
        val hints = mutableListOf<String>()
        val off = service.subscribe { hints += it.pageId }
        service.setProfile(profile("$mapped}"))
        service.hold("phones", true)
        off.close()
        frontmost.emit(safari)
        service.close()
        assertFalse(frontmost.watching)
        assertEquals(emptyList(), hints)
    }

    @Test
    fun `works without a frontmost source (unsupported OS)`() {
        val service = FollowAppService()
        service.setProfile(profile("$mapped}"))
        service.hold("phones", true)
        service.close()
    }

    // --- shared frontmost hub ---------------------------------------------------------------------

    /** Runs replays only when the test says so (the reference's microtask). */
    private class ManualLater : Executor {
        private val tasks = mutableListOf<Runnable>()

        override fun execute(command: Runnable) {
            tasks += command
        }

        fun flush() {
            val due = tasks.toList()
            tasks.clear()
            due.forEach(Runnable::run)
        }
    }

    @Test
    fun `the hub runs one real watcher while any subscriber is started and fans out`() {
        val real = FakeFrontmostApp()
        val hub = FrontmostHub(real, ManualLater())
        val a = hub.subscriber()!!
        val b = hub.subscriber()!!
        val seenA = mutableListOf<String>()
        val seenB = mutableListOf<String>()
        a.start { seenA += it.name }
        b.start { seenB += it.name }
        assertEquals(1, real.starts, "one helper process, not two")
        real.emit(safari)
        a.stop()
        assertTrue(real.watching, "still needed by b")
        real.emit(code)
        b.stop()
        assertFalse(real.watching)
        assertEquals(listOf("Safari"), seenA)
        assertEquals(listOf("Safari", "Code"), seenB)
    }

    @Test
    fun `the hub replays the known app to a late subscriber, asynchronously`() {
        val real = FakeFrontmostApp()
        val later = ManualLater()
        val hub = FrontmostHub(real, later)
        hub.subscriber()!!.start {}
        real.emit(safari)
        val seen = mutableListOf<String>()
        hub.subscriber()!!.start { seen += it.name }
        assertEquals(emptyList(), seen, "never synchronously from start()")
        later.flush()
        assertEquals(listOf("Safari"), seen)
    }

    @Test
    fun `the hub skips a replay that is stale or no longer wanted`() {
        val real = FakeFrontmostApp()
        val later = ManualLater()
        val hub = FrontmostHub(real, later)
        hub.subscriber()!!.start {}
        real.emit(safari)
        val seen = mutableListOf<String>()
        hub.subscriber()!!.start { seen += it.name }
        real.emit(code) // newer than the pending replay
        val stopped = hub.subscriber()!!
        val none = mutableListOf<String>()
        stopped.start { none += it.name }
        stopped.stop()
        later.flush()
        assertEquals(listOf("Code"), seen)
        assertEquals(emptyList(), none)
    }

    @Test
    fun `the hub hands out no subscribers without a real source`() {
        assertNull(FrontmostHub(null).subscriber())
    }

    @Test
    fun `a hub-fed follow service jumps to the current app when a phone connects`() {
        val real = FakeFrontmostApp()
        val later = ManualLater()
        val hub = FrontmostHub(real, later)
        hub.subscriber()!!.start {} // the strip, already watching (e.g. the window's preview)
        real.emit(code)
        val service = FollowAppService(hub.subscriber())
        val hints = mutableListOf<String>()
        service.subscribe { hints += it.pageId }
        service.setProfile(profile("$mapped}"))
        service.hold("phones", true)
        assertEquals(emptyList(), hints)
        later.flush()
        assertEquals(listOf("code"), hints)
        service.close()
    }

    @Test
    fun `the default replay executor delivers off the caller's thread`() {
        val real = FakeFrontmostApp()
        val hub = FrontmostHub(real)
        hub.subscriber()!!.start {}
        real.emit(safari)
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        hub.subscriber()!!.start { got += Thread.currentThread().name }
        assertEquals("mobideck-frontmost-replay", got.poll(5, java.util.concurrent.TimeUnit.SECONDS))
    }
}
