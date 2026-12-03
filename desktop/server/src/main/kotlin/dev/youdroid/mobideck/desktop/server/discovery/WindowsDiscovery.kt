package dev.youdroid.mobideck.desktop.server.discovery

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.session.ServerLogger

/**
 * Phase 7 slot (WIN-PACKAGING owns this file): mDNS advertising on Windows, wired by `windowsEdges`.
 * FOUNDATION state: JmDNS per interface address with the macOS filters ([DiscoveryRules]); Windows
 * specifics (Hyper-V / WSL / VPN adapter names, the firewall's UDP 5353, Bonjour already bound to
 * 5353) land here and in [DiscoveryRules], tested with the [NetworkInterfaceSource] /
 * [MdnsResponderFactory] fakes.
 */
fun windowsDiscovery(logger: ServerLogger): Discovery = JmDnsDiscovery(platform = Platform.Windows, onWarning = logger::warn)
