package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Phase 7 WIN-PACKAGING: mDNS advertising on Windows, wired by `windowsEdges`. JmDNS per interface
 * address with the macOS rules ([DiscoveryRules]: LAN IPv4 only, one responder per subnet), after
 * dropping the adapters Java on Windows names by their description only ([WindowsNetworkInterfaces]).
 *
 * Windows specifics:
 * - Bonjour (iTunes / Apple Devices) or the OS's own mDNS on UDP 5353: JmDNS binds with
 *   SO_REUSEADDR, so both answer; phones see our service either way.
 * - Inbound UDP 5353 and the server port need a firewall rule for a per-user install: the app's
 *   first-run prompt adds one (`WindowsFirewall`); until then a refused send is reported as such
 *   ([DiscoveryRules.describeAdvertiseError]).
 */
fun windowsDiscovery(
    logger: ServerLogger,
    interfaces: NetworkInterfaceSource = SystemNetworkInterfaces,
    responders: MdnsResponderFactory = JmDnsResponderFactory,
    probe: MulticastProbe = SocketMulticastProbe,
    names: InstanceNameProbe = MulticastInstanceNameProbe(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    blockingDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Discovery = JmDnsDiscovery(
    scope = scope,
    interfaces = WindowsNetworkInterfaces(interfaces),
    responders = responders,
    probe = probe,
    names = names,
    platform = Platform.Windows,
    onWarning = logger::warn,
    blockingDispatcher = blockingDispatcher,
)

/**
 * [source] without the Windows adapters a phone on the Wi-Fi cannot reach
 * ([DiscoveryRules.windowsReachable]). Java on Windows names interfaces `eth3`, `wlan0`…, so the
 * shared prefix rules only see them through the description ("Hyper-V Virtual Ethernet Adapter").
 */
class WindowsNetworkInterfaces(private val source: NetworkInterfaceSource) : NetworkInterfaceSource {
    override fun candidates(): List<NetworkCandidate> = DiscoveryRules.windowsReachable(source.candidates())
}
