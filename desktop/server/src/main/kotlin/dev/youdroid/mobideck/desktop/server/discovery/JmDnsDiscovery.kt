package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.storage.ServerIdentity
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [Discovery] over JmDNS: `_mobideck._tcp` with TXT `v`/`id`/`name`, host
 * `mobideck-<id>.local`, only LAN IPv4 addresses ([DiscoveryRules.advertisedIPv4Addresses]) and
 * one responder per subnet, each publishing only its own address (fix-log F5 / F30).
 *
 * Failures never throw: a blocked multicast send (macOS Local Network), an interface that can't
 * be bound or a failed announce goes to [status] (and [onWarning]) once per reason, and the server
 * keeps working by IP / QR code. Registration (probing ~1–2 s per responder) runs in [scope].
 */
class JmDnsDiscovery(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val interfaces: NetworkInterfaceSource = SystemNetworkInterfaces,
    private val responders: MdnsResponderFactory = JmDnsResponderFactory,
    private val probe: MulticastProbe = SocketMulticastProbe,
    private val names: InstanceNameProbe = MulticastInstanceNameProbe(),
    private val platform: Platform = Platform.current(),
    private val onWarning: (String) -> Unit = {},
    /** Where the blocking JmDNS calls run (probing, goodbye packets). */
    private val blockingDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Discovery {
    private val mutableStatus = MutableStateFlow<DiscoveryStatus>(DiscoveryStatus.Stopped)
    override val status: StateFlow<DiscoveryStatus> = mutableStatus.asStateFlow()

    private val lifecycle = Mutex()
    private var attempt: Job? = null
    private val open = mutableListOf<MdnsResponder>()

    override suspend fun advertise(identity: ServerIdentity, port: Int) = lifecycle.withLock {
        withdraw()
        mutableStatus.value = DiscoveryStatus.Starting
        attempt = scope.launch { announce(identity, port) }
    }

    override suspend fun stop() = lifecycle.withLock {
        withdraw()
        mutableStatus.value = DiscoveryStatus.Stopped
    }

    private suspend fun withdraw() {
        attempt?.cancelAndJoin()
        attempt = null
        val closing = synchronized(open) { open.toList().also { open.clear() } }
        if (closing.isNotEmpty()) runInterruptible(blockingDispatcher) { closing.forEach(::closeQuietly) }
    }

    private suspend fun announce(identity: ServerIdentity, port: Int) {
        val failures = mutableListOf<String>()
        val report = ReportOncePerReason { reason ->
            failures += reason
            onWarning(reason)
        }
        val targets = DiscoveryRules.respondersFor(DiscoveryRules.advertisedIPv4Addresses(interfaces.candidates()))
        if (targets.isEmpty()) {
            report(NO_LAN_ADDRESS)
            mutableStatus.value = DiscoveryStatus.Failed(NO_LAN_ADDRESS)
            return
        }
        val instanceName = freeInstanceName(identity.serverName, targets) ?: run {
            report(NO_FREE_NAME)
            mutableStatus.value = DiscoveryStatus.Failed(NO_FREE_NAME)
            return
        }
        val spec = ServiceSpec(instanceName, port, DiscoveryRules.txtRecord(identity))
        val hostLabel = DiscoveryRules.mdnsHostLabel(identity.serverId)
        val announced = mutableListOf<Pair<MdnsResponder, String>>()
        for (target in targets) {
            val responder = runInterruptible(blockingDispatcher) { announceOn(target, hostLabel, spec, report) } ?: continue
            announced += responder to target.address
        }
        publishStatus(announced, failures)
        // JmDNS may still rename during its first announcements (a late conflict); show the final name.
        delay(RENAME_SETTLE_MS)
        publishStatus(announced, failures)
    }

    private fun publishStatus(announced: List<Pair<MdnsResponder, String>>, failures: List<String>) {
        mutableStatus.value = when {
            // A refused send means phones can't see us even though the responders run.
            failures.isNotEmpty() -> DiscoveryStatus.Failed(failures.first())
            announced.isEmpty() -> DiscoveryStatus.Failed(NO_LAN_ADDRESS)
            else -> DiscoveryStatus.Advertising(announced.first().first.currentName(), announced.map { it.second })
        }
    }

    /** The first of `Name`, `Name (2)` … `Name (10)` nobody announces yet, or null. */
    private suspend fun freeInstanceName(base: String, targets: List<NetworkCandidate>): String? {
        val taken = runInterruptible(blockingDispatcher) {
            targets.flatMap { target ->
                runCatching { InetAddress.getByName(target.address) }.getOrNull()?.let(names::takenNames).orEmpty()
            }.toSet()
        }
        return (1..MAX_NAME_ATTEMPTS).map { DiscoveryRules.instanceName(base, it) }.firstOrNull { it !in taken }
    }

    /** Probes, opens and registers on one address; returns the responder, or null on failure. */
    private fun announceOn(target: NetworkCandidate, hostLabel: String, spec: ServiceSpec, report: ReportOncePerReason): MdnsResponder? {
        val address = try {
            InetAddress.getByName(target.address)
        } catch (error: UnknownHostException) {
            report(DiscoveryRules.describeAdvertiseError(error, platform))
            return null
        }
        probe.probe(address)?.let { report(DiscoveryRules.describeAdvertiseError(it, platform)) }
        return try {
            val responder = responders.open(address, hostLabel)
            synchronized(open) { open += responder }
            responder.register(spec)
            responder
        } catch (error: IOException) {
            report(DiscoveryRules.describeAdvertiseError(error, platform))
            null
        }
    }

    private fun closeQuietly(responder: MdnsResponder) {
        try {
            responder.close()
        } catch (_: IOException) {
            // Already gone: nothing left to withdraw.
        }
    }

    companion object {
        const val MAX_NAME_ATTEMPTS = 10
        private const val RENAME_SETTLE_MS = 5_000L
        const val NO_FREE_NAME = "no free mDNS name after $MAX_NAME_ATTEMPTS attempts"
        const val NO_LAN_ADDRESS = "No local network connection to advertise on; phones can still connect by IP address or QR code"
    }
}
