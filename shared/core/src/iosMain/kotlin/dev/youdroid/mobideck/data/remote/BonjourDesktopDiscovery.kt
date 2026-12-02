@file:OptIn(ExperimentalForeignApi::class)
@file:Suppress("DEPRECATION") // NSNetService: the replacement (nw_browser) cannot resolve to an IPv4 address on its own.

package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import platform.Foundation.NSData
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.darwin.NSObject

/**
 * Finds companions advertising `_mobideck._tcp` with Bonjour — the iOS counterpart of
 * `NsdDesktopDiscovery`, producing the same endpoints.
 *
 * The app's Info.plist must declare `NSBonjourServices` (`_mobideck._tcp`) and
 * `NSLocalNetworkUsageDescription`; the first browse shows the local-network prompt. A denied
 * prompt or failed search surfaces as "nothing found"; manual entry still works.
 *
 * Runs on the main thread: `NSNetServiceBrowser` delivers to the run loop it was started on.
 */
class BonjourDesktopDiscovery : DesktopDiscovery {

    override fun discover(): Flow<List<DesktopEndpoint>> = callbackFlow {
        val browser = BonjourBrowser(
            onChange = { trySend(it) },
            onFailed = { close() },
        )
        browser.start()
        awaitClose { browser.stop() }
    }.flowOn(Dispatchers.Main)
}

/** How long one service may take to resolve to an address before Bonjour gives up on it. */
private const val RESOLVE_TIMEOUT_SECONDS = 5.0

/** One browse session. Main-thread confined, so its maps need no lock. */
private class BonjourBrowser(
    private val onChange: (List<DesktopEndpoint>) -> Unit,
    private val onFailed: () -> Unit,
) : NSObject(), NSNetServiceBrowserDelegateProtocol, NSNetServiceDelegateProtocol {

    private val browser = NSNetServiceBrowser()
    /** Strong references: an NSNetService being resolved is dropped by ARC otherwise. */
    private val services = HashMap<String, NSNetService>()
    private val found = DiscoveredDesktops()
    private var stopped = false

    fun start() {
        browser.delegate = this
        onChange(found.snapshot())
        browser.searchForServicesOfType("$MOBIDECK_SERVICE_TYPE.", inDomain = "local.")
    }

    fun stop() {
        stopped = true
        browser.stop()
        browser.delegate = null
        services.values.forEach { service ->
            service.stop()
            service.delegate = null
        }
        services.clear()
    }

    @ObjCSignatureOverride
    override fun netServiceBrowser(browser: NSNetServiceBrowser, didFindService: NSNetService, moreComing: Boolean) {
        if (stopped) return
        val name = didFindService.name
        services.remove(name)?.stop()
        services[name] = didFindService
        didFindService.delegate = this
        didFindService.resolveWithTimeout(RESOLVE_TIMEOUT_SECONDS)
    }

    @ObjCSignatureOverride
    override fun netServiceBrowser(browser: NSNetServiceBrowser, didRemoveService: NSNetService, moreComing: Boolean) {
        val name = didRemoveService.name
        services.remove(name)?.let { service ->
            service.stop()
            service.delegate = null
        }
        found.remove(name)
        if (!stopped) onChange(found.snapshot())
    }

    override fun netServiceBrowser(browser: NSNetServiceBrowser, didNotSearch: Map<Any?, *>) {
        if (!stopped) onFailed()
    }

    override fun netServiceDidResolveAddress(sender: NSNetService) {
        if (stopped) return
        val host = sender.addresses?.firstNotNullOfOrNull { (it as? NSData)?.let(::ipv4FromSockaddr) } ?: return
        val endpoint = discoveredEndpoint(
            serviceName = sender.name,
            host = host,
            port = sender.port.toInt(),
            txt = txtRecord(sender.TXTRecordData()),
        )
        found.put(sender.name, endpoint)
        onChange(found.snapshot())
    }
}
