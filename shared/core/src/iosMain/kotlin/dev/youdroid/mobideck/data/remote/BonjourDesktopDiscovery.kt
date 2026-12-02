@file:OptIn(ExperimentalForeignApi::class)

package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.DiscoveryState
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import platform.Network.nw_browse_descriptor_create_bonjour_service
import platform.Network.nw_browse_descriptor_set_include_txt_record
import platform.Network.nw_browse_result_change_result_added
import platform.Network.nw_browse_result_change_result_removed
import platform.Network.nw_browse_result_change_txt_record_changed
import platform.Network.nw_browse_result_copy_endpoint
import platform.Network.nw_browse_result_copy_txt_record_object
import platform.Network.nw_browse_result_get_changes
import platform.Network.nw_browser_cancel
import platform.Network.nw_browser_create
import platform.Network.nw_browser_set_browse_results_changed_handler
import platform.Network.nw_browser_set_queue
import platform.Network.nw_browser_set_state_changed_handler
import platform.Network.nw_browser_start
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_current_path
import platform.Network.nw_connection_create
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_endpoint_get_address
import platform.Network.nw_endpoint_get_bonjour_service_name
import platform.Network.nw_endpoint_get_port
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_get_error_domain
import platform.Network.nw_ip_options_set_version
import platform.Network.nw_ip_version_4
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_path_copy_effective_remote_endpoint
import platform.Network.nw_protocol_stack_copy_internet_protocol
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.Network.nw_txt_record_apply
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationState
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSEC_PER_SEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/**
 * Finds companions advertising `_mobideck._tcp` with Network.framework — the iOS counterpart of
 * `NsdDesktopDiscovery`, producing the same endpoints.
 *
 * `nw_browser` finds the services (with their TXT records); each one is resolved to an IPv4
 * address and port by opening an IPv4-only `nw_connection` to it and reading the path's remote
 * endpoint, then cancelled right away. The companion sees a TCP connection that closes without a
 * WebSocket upgrade, which it ignores.
 *
 * The app's Info.plist must declare `NSBonjourServices` (`_mobideck._tcp`) and
 * `NSLocalNetworkUsageDescription`; the first browse shows the local-network prompt. A refused
 * prompt is reported as [DiscoveryState.LocalNetworkDenied] (see [browserReaction]).
 *
 * Everything runs on the main queue, so the session's maps need no lock.
 */
class BonjourDesktopDiscovery : DesktopDiscovery {

    override fun discover(): Flow<DiscoveryState> = callbackFlow {
        val session = BonjourBrowseSession(
            onUpdate = { trySend(it) },
            onFailed = { close() },
        )
        session.start()
        awaitClose { session.stop() }
    }.flowOn(Dispatchers.Main)
}

/** How long one service may take to resolve to an address before it is skipped. */
private const val RESOLVE_TIMEOUT_SECONDS = 5L

/**
 * A browser may report ready and only then fall back to waiting on a refused local network. Ready
 * is published after this grace period unless a refusal came in meanwhile, so a retry from the
 * explainer doesn't flash the connect screen.
 */
private const val READY_GRACE_MS = 1_000L

/**
 * A refusal from a waiting browser is shown only after this long, and only while the app is active:
 * the first browse reports PolicyDenied while the system "Allow local network?" alert is still up
 * (see [LocalNetworkDenialGate]). Also the pause after the app becomes active again, so the browser
 * can turn ready first when the user tapped Allow.
 */
private const val DENIAL_SETTLE_MS = 1_500L

/** One browse. Main-queue confined. */
private class BonjourBrowseSession(
    private val onUpdate: (DiscoveryState) -> Unit,
    private val onFailed: () -> Unit,
) {
    private val queue = dispatch_get_main_queue()
    private val browser: NSObject? = nw_browser_create(
        nw_browse_descriptor_create_bonjour_service(MOBIDECK_SERVICE_TYPE, "local.").also {
            nw_browse_descriptor_set_include_txt_record(it, true)
        },
        nw_parameters_create(),
    )
    /** In-flight resolutions by service name; cancelled when the service goes or the browse stops. */
    private val resolving = HashMap<String, NSObject>()
    private val found = DiscoveredDesktops()
    private var stopped = false
    private val denial = LocalNetworkDenialGate()
    /** UIApplicationDidBecomeActive observer: re-checks a held refusal once the system alert is gone. */
    private var activeObserver: Any? = null

    fun start() {
        nw_browser_set_queue(browser, queue)
        nw_browser_set_state_changed_handler(browser) { state, error ->
            onBrowserState(state, error)
        }
        nw_browser_set_browse_results_changed_handler(browser) { old, new, _ ->
            onResultChanged(old, new)
        }
        activeObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationDidBecomeActiveNotification,
            null,
            NSOperationQueue.mainQueue,
        ) { _ -> settleDenialLater() }
        nw_browser_start(browser)
    }

    fun stop() {
        stopped = true
        activeObserver?.let(NSNotificationCenter.defaultCenter::removeObserver)
        activeObserver = null
        nw_browser_set_state_changed_handler(browser, null)
        nw_browser_set_browse_results_changed_handler(browser, null)
        nw_browser_cancel(browser)
        resolving.values.forEach(::cancelConnection)
        resolving.clear()
    }

    private fun onBrowserState(state: UInt, error: NSObject?) {
        if (stopped) return
        val dnsError = error?.let { dnsErrorCode(nw_error_get_error_domain(it), nw_error_get_error_code(it)) }
        when (browserReaction(browserPhase(state), dnsError)) {
            BrowserReaction.PublishResults -> {
                if (denial.ready()) {
                    // Access was just allowed: take the explainer down now.
                    onUpdate(DiscoveryState.Browsing(found.snapshot()))
                } else {
                    after(READY_GRACE_MS) { if (!denial.refusing) onUpdate(DiscoveryState.Browsing(found.snapshot())) }
                }
            }
            BrowserReaction.PublishDenied -> {
                denial.waitingDenied()
                settleDenialLater()
            }
            BrowserReaction.PublishDeniedThenStop -> {
                denial.failedDenied()
                onUpdate(DiscoveryState.LocalNetworkDenied)
                onFailed()
            }
            BrowserReaction.Stop -> onFailed()
            BrowserReaction.Ignore -> Unit
        }
    }

    /** Shows a held refusal after [DENIAL_SETTLE_MS] if the app is active by then (no system alert up). */
    private fun settleDenialLater() {
        after(DENIAL_SETTLE_MS) {
            if (denial.settle(appActive = appIsActive())) onUpdate(DiscoveryState.LocalNetworkDenied)
        }
    }

    /** Runs [block] on the main queue after [ms], unless the browse has stopped by then. */
    private fun after(ms: Long, block: () -> Unit) {
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, ms * NSEC_PER_MSEC.toLong()), queue) {
            if (!stopped) block()
        }
    }

    private fun onResultChanged(old: NSObject?, new: NSObject?) {
        if (stopped) return
        val changes = nw_browse_result_get_changes(old, new)
        val removed = changes and nw_browse_result_change_result_removed.toULong() != 0uL
        val addedOrUpdated = changes and
            (nw_browse_result_change_result_added or nw_browse_result_change_txt_record_changed).toULong() != 0uL
        if (removed) old?.let(::serviceName)?.let(::forget)
        if (addedOrUpdated && new != null) resolve(new)
    }

    private fun forget(name: String) {
        resolving.remove(name)?.let(::cancelConnection)
        found.remove(name)
        onUpdate(DiscoveryState.Browsing(found.snapshot()))
    }

    private fun resolve(result: NSObject) {
        val name = serviceName(result) ?: return
        val txt = txtRecord(nw_browse_result_copy_txt_record_object(result))
        resolving.remove(name)?.let(::cancelConnection)
        val connection = nw_connection_create(nw_browse_result_copy_endpoint(result), ipv4TcpParameters()) ?: return
        resolving[name] = connection
        nw_connection_set_queue(connection, queue)
        nw_connection_set_state_changed_handler(connection) { state, _ ->
            when (state) {
                nw_connection_state_ready -> {
                    onResolved(name, connection, txt)
                    finishResolving(name, connection)
                }
                // Waiting means it can't reach the address right now: skip it rather than retry forever.
                nw_connection_state_waiting, nw_connection_state_failed -> finishResolving(name, connection)
                else -> Unit
            }
        }
        nw_connection_start(connection)
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, RESOLVE_TIMEOUT_SECONDS * NSEC_PER_SEC.toLong()), queue) {
            finishResolving(name, connection)
        }
    }

    private fun onResolved(name: String, connection: NSObject, txt: Map<String, String>) {
        if (stopped || resolving[name] !== connection) return
        val remote = nw_path_copy_effective_remote_endpoint(nw_connection_copy_current_path(connection)) ?: return
        val host = ipv4Address(remote) ?: return
        val port = nw_endpoint_get_port(remote).toInt()
        found.put(name, discoveredEndpoint(serviceName = name, host = host, port = port, txt = txt))
        onUpdate(DiscoveryState.Browsing(found.snapshot()))
    }

    /** Drops [connection] once it answered, failed or timed out (a newer resolution of [name] is kept). */
    private fun finishResolving(name: String, connection: NSObject) {
        if (resolving[name] === connection) resolving.remove(name)
        cancelConnection(connection)
    }
}

private fun cancelConnection(connection: NSObject) {
    nw_connection_set_state_changed_handler(connection, null)
    nw_connection_cancel(connection)
}

/**
 * Plain TCP over IPv4 only: the WebSocket URL is built as `ws://host:port` (same as Android).
 *
 * Not `nw_parameters_create_secure_tcp(NW_PARAMETERS_DISABLE_PROTOCOL, …)`: Kotlin/Native bridges
 * that sentinel block into a new block, Network.framework no longer recognises it by identity and
 * configures TLS instead. The resolve connection then sent a TLS ClientHello to the companion's
 * plain WebSocket port and never became ready, so no computer was ever listed (seen on the
 * simulator: the first byte the companion received was 22, a TLS handshake record).
 */
private fun ipv4TcpParameters(): NSObject? {
    val parameters = nw_parameters_create()
    val stack = nw_parameters_copy_default_protocol_stack(parameters)
    nw_protocol_stack_set_transport_protocol(stack, nw_tcp_create_options())
    nw_ip_options_set_version(nw_protocol_stack_copy_internet_protocol(stack), nw_ip_version_4)
    return parameters
}

private fun serviceName(result: NSObject): String? =
    nw_endpoint_get_bonjour_service_name(nw_browse_result_copy_endpoint(result))?.toKString()

/** The dotted IPv4 address of an address endpoint, or null for IPv6 / non-address endpoints. */
private fun ipv4Address(endpoint: NSObject): String? {
    val sockaddr = nw_endpoint_get_address(endpoint) ?: return null
    val length = sockaddr.pointed.sa_len.toInt()
    return ipv4FromSockaddr(sockaddr.reinterpret<ByteVar>().readBytes(length))
}

/** The TXT record as text values; entries without a value or that are not UTF-8 are skipped. */
private fun txtRecord(record: NSObject?): Map<String, String> {
    if (record == null) return emptyMap()
    val entries = HashMap<String, String>()
    nw_txt_record_apply(record) { key, _, value, valueLength ->
        val name = key?.toKString()
        val bytes = value?.reinterpret<ByteVar>()?.readBytes(valueLength.toInt())
        if (name != null && bytes != null) txtValue(bytes)?.let { entries[name] = it }
        true
    }
    return entries
}

/** False while a system alert (such as the Local Network prompt) is over the app, or in the background. */
private fun appIsActive(): Boolean =
    UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive
