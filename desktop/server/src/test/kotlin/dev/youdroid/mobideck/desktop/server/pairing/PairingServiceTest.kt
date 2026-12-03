package dev.youdroid.mobideck.desktop.server.pairing

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryDeviceStore
import dev.youdroid.mobideck.desktop.server.storage.DeviceRecord
import dev.youdroid.mobideck.desktop.server.storage.DeviceStore
import dev.youdroid.mobideck.desktop.server.storage.FileDeviceStore
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume

/** Ports pairing.test.ts. */
class PairingServiceTest {
    private val device = "3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f"
    private val dir = Files.createTempDirectory("mobideck-pairing-").resolve("home")
    private val clock = FakeClock(1_767_323_045_006L) // 2026-01-02T03:04:05.006Z
    private var next = 100_000
    private val service = PairingService(FileDeviceStore(dir), clock, generateCode = { (next++).toString() })

    @AfterTest
    fun tearDown() {
        dir.parent.toFile().deleteRecursively()
    }

    @Test
    fun `generates 6-digit codes`() {
        repeat(200) { assertTrue(Regex("^\\d{6}$").matches(generatePairingCode())) }
    }

    @Test
    fun `generates 32-byte base64url tokens`() {
        val token = generateToken()
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(token), token)
        assertEquals(32, Base64.getUrlDecoder().decode(token).size)
    }

    @Test
    fun `hashes tokens as sha256 hex and verifies them`() {
        val token = generateToken()
        val hash = hashToken(token)
        assertTrue(Regex("^[0-9a-f]{64}$").matches(hash))
        assertTrue(verifyToken(token, hash))
        assertFalse(verifyToken("${token}x", hash))
        assertFalse(safeEqual("123456", "12345"))
        // Same digest as Node's createHash('sha256').update(token, 'utf8').digest('hex').
        assertEquals("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08", hashToken("test"))
    }

    @Test
    fun `announces the first code`() {
        assertEquals("100000", service.code)
        assertEquals("100000", service.codes.value)
    }

    @Test
    fun `pairs with the right code, stores only the hash privately, and rotates`() {
        Assume.assumeTrue("POSIX file permissions (none on Windows)", Platform.current() != Platform.Windows)
        val outcome = assertIs<PairOutcome.Ok>(service.pair(device, "Pixel 9", "100000"))
        assertEquals("100001", service.code)
        val file = Files.readString(dir.resolve("devices.json"))
        assertFalse(file.contains(outcome.token), "raw token must never be written to disk")
        assertTrue(file.contains(hashToken(outcome.token)))
        assertEquals("2026-01-02T03:04:05.006Z", outcome.device.pairedAt)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("devices.json"))))
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)))
        assertFalse(outcome.toString().contains(outcome.token), "the token stays out of logs")
        // The used code no longer works.
        assertIs<PairOutcome.BadCode>(service.pair(device, "Pixel 9", "100000"))
    }

    @Test
    fun `authenticates with the token, refreshes lastSeenAt and the name, rejects a wrong one`() {
        val outcome = assertIs<PairOutcome.Ok>(service.pair(device, "Pixel 9", "100000"))
        clock.advance(60_000)
        val authenticated = assertNotNull(service.authenticate(device, "Pixel 10", outcome.token))
        assertEquals("Pixel 10", authenticated.deviceName)
        assertEquals("2026-01-02T03:05:05.006Z", authenticated.lastSeenAt)
        assertEquals("Pixel 10", assertNotNull(service.authenticate(device, "", outcome.token)).deviceName, "an empty name keeps the stored one")
        assertNull(service.authenticate(device, "Pixel 9", generateToken()))
        assertNull(service.authenticate("00000000-0000-0000-0000-000000000000", "x", outcome.token))
    }

    @Test
    fun `rotates after 5 failures and restarts the counter`() {
        for (i in 1 until MAX_FAILED_ATTEMPTS) assertEquals(PairOutcome.BadCode(MAX_FAILED_ATTEMPTS - i), service.pair(device, "P", "999999"))
        assertEquals("100000", service.code)
        assertEquals(PairOutcome.TooManyAttempts, service.pair(device, "P", "999999"))
        assertEquals("100001", service.code)
        assertIs<PairOutcome.BadCode>(service.pair(device, "P", "999999"))
        assertIs<PairOutcome.Ok>(service.pair(device, "P", "100001"))
    }

    @Test
    fun `rotate resets the failed-attempt counter`() {
        repeat(4) { service.pair(device, "P", "999999") }
        service.rotate()
        assertEquals(PairOutcome.BadCode(4), service.pair(device, "P", "999999"))
    }

    @Test
    fun `revokes a device`() {
        val outcome = assertIs<PairOutcome.Ok>(service.pair(device, "Pixel 9", "100000"))
        assertTrue(service.isStillPaired(device, hashToken(outcome.token)))
        assertTrue(service.revoke(device))
        assertFalse(service.revoke(device))
        assertFalse(service.isStillPaired(device, hashToken(outcome.token)))
        assertNull(service.authenticate(device, "Pixel 9", outcome.token))
    }

    @Test
    fun `re-pairing replaces the old token`() {
        val first = assertIs<PairOutcome.Ok>(service.pair(device, "Pixel 9", "100000"))
        val second = assertIs<PairOutcome.Ok>(service.pair(device, "Pixel 9", "100001"))
        assertNull(service.authenticate(device, "Pixel 9", first.token))
        assertNotNull(service.authenticate(device, "Pixel 9", second.token))
        assertEquals(1, FileDeviceStore(dir).list().size)
    }

    @Test
    fun `a revoke that lands while a hello is authenticating is not undone`() {
        val store = InterleavingDeviceStore(InMemoryDeviceStore())
        val racing = PairingService(store, clock, generateCode = { "123456" })
        val outcome = assertIs<PairOutcome.Ok>(racing.pair(device, "Pixel 9", "123456"))
        var revoker: Thread? = null
        store.afterGet = {
            store.afterGet = null
            // The user clicks Remove between authenticate's read and its write.
            revoker = thread { racing.revoke(device) }.also { it.join(300) }
        }

        racing.authenticate(device, "Pixel 9", outcome.token)
        revoker!!.join()

        assertNull(store.get(device), "the revoked device was written back")
        assertFalse(racing.isStillPaired(device, hashToken(outcome.token)))
    }

    @Test
    fun `a re-pair that lands while a hello is authenticating keeps the new token`() {
        val store = InterleavingDeviceStore(InMemoryDeviceStore())
        var codes = 0
        val racing = PairingService(store, clock, generateCode = { "00000${codes++}" })
        val first = assertIs<PairOutcome.Ok>(racing.pair(device, "Pixel 9", "000000"))
        var second: PairOutcome? = null
        var pairer: Thread? = null
        store.afterGet = {
            store.afterGet = null
            pairer = thread { second = racing.pair(device, "Pixel 9", "000001") }.also { it.join(300) }
        }

        racing.authenticate(device, "Pixel 9", first.token)
        pairer!!.join()

        val fresh = assertIs<PairOutcome.Ok>(second)
        assertTrue(racing.isStillPaired(device, hashToken(fresh.token)))
    }

    /** Runs [afterGet] right after a read, to force a second caller into a read-modify-write. */
    private class InterleavingDeviceStore(private val inner: DeviceStore) : DeviceStore by inner {
        @Volatile var afterGet: (() -> Unit)? = null

        override fun get(deviceId: String): DeviceRecord? = inner.get(deviceId).also { afterGet?.invoke() }
    }
}
