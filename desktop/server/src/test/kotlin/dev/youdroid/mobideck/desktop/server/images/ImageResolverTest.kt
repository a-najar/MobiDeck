package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ProcessLauncher
import dev.youdroid.mobideck.desktop.server.actions.ProcessOutcome
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.session.ProfileImages
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assume

/** Ports images/resolver.test.ts and publisher.test.ts. Nothing is spawned: loaders and launchers are fakes. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageResolverTest {
    private fun profile(keys: String): ProfileConfig {
        val result = parseConfigText("""{"name":"T","columns":4,"rows":2,"pages":[{"id":"p","name":"P","keys":[$keys]}]}""")
        return (result as? ConfigResult.Ok)?.config ?: error(result.toString())
    }

    private fun pngFor(seed: Int) = encodeRgbaPng(2, 2, ByteArray(16) { seed.toByte() })

    /** One distinct PNG per source; records every call. */
    private class FakeLoader(val fail: MutableMap<String, String> = mutableMapOf(), val png: (Int) -> ByteArray) : ImageLoader {
        val calls = mutableListOf<String>()
        private val seeds = mutableMapOf<String, Int>()

        override suspend fun load(source: ImageSource): ByteArray {
            synchronized(calls) { calls += source.id }
            fail[source.id]?.let { throw ImageLoadException(it) }
            val seed = synchronized(seeds) { seeds.getOrPut(source.id) { seeds.size + 1 } }
            return png(seed)
        }
    }

    private class Warnings : ServerLogger {
        val lines = mutableListOf<String>()

        override fun info(message: String) = Unit

        override fun warn(message: String) {
            synchronized(lines) { lines += message }
        }

        override fun error(message: String) = Unit
    }

    private val keys = listOf(
        """{"id":"spotify","slot":0,"label":"S","action":{"type":"openApp","app":"Spotify"}}""",
        """{"id":"spotify2","slot":1,"label":"S2","image":"app:Spotify","action":{"type":"text","text":"x"}}""",
        """{"id":"file","slot":2,"label":"F","image":"~/icons/obs.png","action":{"type":"text","text":"x"}}""",
        """{"id":"none","slot":3,"label":"N","image":null,"action":{"type":"openApp","app":"Notes"}}""",
        """{"id":"plain","slot":4,"label":"P","action":{"type":"hotkey","keys":["cmd","c"]}}""",
    )
    private val context = SourceContext(Platform.Mac, Paths.get("/home/me/.mobideck"), Paths.get("/home/me"))

    /** Where `~/icons/obs.png` resolves: `/home/me/icons/obs.png`, or `\home\me\icons\obs.png` on Windows. */
    private val obsPng = context.homeDir.resolve("icons").resolve("obs.png").toString()

    private inner class Setup(fail: Map<String, String> = emptyMap(), val mtimes: MutableMap<String, Long> = mutableMapOf(obsPng to 1L)) {
        val loader = FakeLoader(fail.toMutableMap(), ::pngFor)
        val warnings = Warnings()
        val resolver = ImageResolver(loader, context, warnings, mtime = { mtimes[it] }, io = Dispatchers.Unconfined)
    }

    @Test
    fun `uses the icon of a full app path written by the deck editor, cached by its mtime`() : Unit = runBlocking {
        val app = "/Applications/Adobe X/X.app"
        val setup = Setup(mtimes = mutableMapOf(app to 5L))
        val config = profile("""{"id":"x","slot":0,"label":"X","action":{"mac":{"type":"openApp","app":"$app"}}}""")
        assertNotNull(setup.resolver.resolve(config).byKey["x"])
        setup.resolver.resolve(config)
        assertEquals(listOf("app:$app"), setup.loader.calls)
        setup.mtimes[app] = 6 // app updated → icon re-extracted
        setup.resolver.resolve(config)
        assertEquals(2, setup.loader.calls.size)
    }

    @Test
    fun `resolves explicit, file and automatic openApp images and dedupes identical sources`() : Unit = runBlocking {
        val setup = Setup()
        val images = setup.resolver.resolve(profile(keys.joinToString(",")))
        assertEquals(listOf("file", "spotify", "spotify2"), images.byKey.keys.sorted())
        assertEquals(images.byKey["spotify"], images.byKey["spotify2"])
        assertEquals(2, images.byHash.size)
        images.byHash.forEach { (hash, bytes) -> assertEquals(hash, sha256Hex(bytes)) }
        assertEquals(listOf("app:Spotify", "file:$obsPng"), setup.loader.calls.sorted())
        assertEquals(emptyList(), setup.warnings.lines)
    }

    @Test
    fun `omits failed images with one warning per key and never throws`() : Unit = runBlocking {
        val setup = Setup(mapOf("app:Spotify" to "Application not found: Spotify"), mutableMapOf())
        val images = setup.resolver.resolve(profile(keys.joinToString(",")))
        assertEquals(0, images.byKey.size)
        assertEquals(3, setup.warnings.lines.size)
        assertTrue(setup.warnings.lines.single { "\"spotify\"" in it }.contains("icon of \"Spotify\" (Application not found: Spotify)"))
        assertTrue(setup.warnings.lines.single { "\"spotify2\"" in it }.contains("image \"app:Spotify\""))
        assertTrue(setup.warnings.lines.single { "\"file\"" in it }.contains("file not found: $obsPng"))
    }

    @Test
    fun `rejects loader output that is not a valid key image`() : Unit = runBlocking {
        val warnings = Warnings()
        val resolver = ImageResolver({ encodeRgbaPng(300, 1, ByteArray(1200)) }, context, warnings, io = Dispatchers.Unconfined)
        val images = resolver.resolve(profile(keys[1]))
        assertEquals(0, images.byKey.size)
        assertTrue(warnings.lines.single().contains("more than 256×256"))
    }

    @Test
    fun `caches by source and mtime - a reload reconverts only what changed`() : Unit = runBlocking {
        val setup = Setup()
        val config = profile(keys.joinToString(","))
        setup.resolver.resolve(config)
        setup.loader.calls.clear()
        setup.resolver.resolve(config)
        assertEquals(emptyList(), setup.loader.calls, "nothing reconverted")
        setup.mtimes[obsPng] = 2
        setup.resolver.resolve(config)
        assertEquals(listOf("file:$obsPng"), setup.loader.calls)
    }

    @Test
    fun `does not cache failures`() : Unit = runBlocking {
        val setup = Setup(mapOf("app:Spotify" to "not yet installed"))
        setup.resolver.resolve(profile(keys[0]))
        setup.loader.fail.remove("app:Spotify")
        assertEquals(1, setup.resolver.resolve(profile(keys[0])).byKey.size)
        assertEquals(listOf("app:Spotify", "app:Spotify"), setup.loader.calls)
    }

    @Test
    fun `limits concurrent conversions`() : Unit = runBlocking {
        val running = AtomicInteger()
        var peak = 0
        val resolver = ImageResolver(
            loader = {
                val now = running.incrementAndGet()
                synchronized(this@ImageResolverTest) { peak = maxOf(peak, now) }
                delay(5)
                running.decrementAndGet()
                pngFor(now)
            },
            context = context,
            concurrency = 2,
            io = Dispatchers.Default,
        )
        val many = (0 until 6).joinToString(",") { """{"id":"k$it","slot":$it,"label":"","image":"app:App$it","action":{"type":"text","text":"x"}}""" }
        resolver.resolve(profile(many))
        assertEquals(2, peak)
    }

    @Test
    fun `load serves the editor from the same cache`() : Unit = runBlocking {
        val setup = Setup()
        setup.resolver.resolve(profile(keys[1]))
        val outcome = setup.resolver.load(ImageSource.App("Spotify"))
        assertTrue(outcome is ImageOutcome.Ok)
        assertEquals(listOf("app:Spotify"), setup.loader.calls, "no second conversion")
        assertEquals(ImageOutcome.Failed("file not found: /nope.png"), setup.resolver.load(ImageSource.File("/nope.png")))
    }

    // ---- ProcessImageLoader ----

    private fun launcherWriting(png: ByteArray, seen: MutableList<Command>) = ProcessLauncher { command, _ ->
        seen += command
        val out = command.env["MD_OUT"] ?: command.args.last()
        Files.write(Paths.get(out), png)
        ProcessOutcome.Succeeded
    }

    @Test
    fun `runs the platform commands in a private temp dir, returns the output and cleans up`() : Unit = runBlocking {
        val seen = mutableListOf<Command>()
        var workDir: Path? = null
        val loader = ProcessImageLoader(Platform.Mac, launcherWriting(pngFor(9), seen), makeWorkDir = {
            Files.createTempDirectory("mobideck-img-").also { workDir = it }
        })
        assertContentEquals(pngFor(9), loader.load(ImageSource.App("Finder")))
        assertEquals(2, seen.size)
        assertEquals("Finder", seen[0].env["MD_APP"])
        assertFalse(Files.exists(workDir!!), "temp dir removed")
    }

    @Test
    fun `cleans up when a command fails and reports unsupported platforms`(): Unit = runBlocking {
        var workDir: Path? = null
        val loader = ProcessImageLoader(
            Platform.Mac,
            { _, _ -> ProcessOutcome.Failed("execution error: Error: Application not found: Nope (-2700)") },
            makeWorkDir = { Files.createTempDirectory("mobideck-img-").also { workDir = it } },
        )
        val error = assertFailsWith<ImageLoadException> { loader.load(ImageSource.File("/x.png")) }
        assertEquals("Application not found: Nope", error.message)
        assertFalse(Files.exists(workDir!!))
        assertFailsWith<ImageLoadException> { ProcessImageLoader(Platform.Unsupported, { _, _ -> ProcessOutcome.Succeeded }).load(ImageSource.App("x")) }
    }

    @Test
    fun `the default work dir is private`() : Unit = runBlocking {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        var mode: String? = null
        val loader = ProcessImageLoader(Platform.Mac, { command, _ ->
            val dir = Paths.get(command.args.last()).parent
            mode = java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(dir))
            Files.write(Paths.get(command.args.last()), pngFor(1))
            ProcessOutcome.Succeeded
        })
        loader.load(ImageSource.File("/x.png"))
        assertEquals("rwx------", mode)
    }

    // ---- LayoutPublisher (publisher.test.ts) ----

    private val configA = profile("")
    private fun named(name: String) = configA.copy(name = name)
    private fun imagesFor(tag: String) = ProfileImages(mapOf("k" to tag), emptyMap())
    private fun label(config: ProfileConfig, images: ProfileImages) = "${config.name}:${images.byKey["k"] ?: "-"}"

    @Test
    fun `publisher applies once, with images, when they resolve in time`() = runTest {
        val applied = mutableListOf<String>()
        val publisher = LayoutPublisher({ imagesFor(it.name) }, { c, i -> applied += label(c, i) }, backgroundScope, timeoutMs = 1_000)
        publisher.publish(named("a"))
        assertEquals(listOf("a:a"), applied)
    }

    @Test
    fun `publisher applies without images after the timeout, then again when they arrive`() = runTest {
        val applied = mutableListOf<String>()
        val slow = CompletableDeferred<ProfileImages>()
        val publisher = LayoutPublisher({ slow.await() }, { c, i -> applied += label(c, i) }, backgroundScope, timeoutMs = 20)
        publisher.publish(named("a"))
        assertEquals(listOf("a:-"), applied)
        slow.complete(imagesFor("late"))
        publisher.idle()
        assertEquals(listOf("a:-", "a:late"), applied)
    }

    @Test
    fun `a newer publish supersedes a slower older one`() = runTest {
        val applied = mutableListOf<String>()
        val first = CompletableDeferred<ProfileImages>()
        val second = CompletableDeferred<ProfileImages>()
        val queue = ArrayDeque(listOf(first, second))
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val publisher = LayoutPublisher({ queue.removeFirst().await() }, { c, i -> applied += label(c, i) }, scope, timeoutMs = 1_000)
        val one = scope.async { publisher.publish(named("old")) }
        val two = scope.async { publisher.publish(named("new")) }
        yield()
        second.complete(imagesFor("new"))
        two.await()
        first.complete(imagesFor("old"))
        one.await()
        assertEquals(listOf("new:new"), applied)
    }

    @Test
    fun `publisher falls back to no images when resolution throws`() = runTest {
        val applied = mutableListOf<ProfileImages>()
        val warnings = Warnings()
        val publisher = LayoutPublisher({ throw IllegalStateException("kaput") }, { _, i -> applied += i }, backgroundScope, warnings)
        publisher.publish(named("a"))
        assertEquals(listOf(ProfileImages.NONE), applied)
        assertTrue(warnings.lines.single().contains("kaput"))
    }
}
