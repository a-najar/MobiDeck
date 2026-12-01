package dev.youdroid.mobideck.data.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Finds companions advertising `_mobideck._tcp` via the platform mDNS stack.
 *
 * Requires local-network access (ACCESS_LOCAL_NETWORK on Android 17+ for apps targeting 37);
 * the UI asks for it before collecting this flow.
 */
class NsdDesktopDiscovery(context: Context) : DesktopDiscovery {

    private val nsd: NsdManager = requireNotNull(context.applicationContext.getSystemService(NsdManager::class.java)) {
        "NsdManager unavailable"
    }

    override fun discover(): Flow<List<DesktopEndpoint>> = callbackFlow {
        val found = LinkedHashMap<String, DesktopEndpoint>()
        fun publish() = trySend(synchronized(found) { found.values.sortedBy { it.name.lowercase() } })
        val resolver = createResolver { serviceName, endpoint ->
            synchronized(found) { found[serviceName] = endpoint }
            publish()
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = resolver.resolve(info)
            override fun onServiceLost(info: NsdServiceInfo) {
                resolver.forget(info)
                synchronized(found) { found.remove(info.serviceName) }
                publish()
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close() // surfaces as "nothing found"; manual entry still works
            }
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        publish()
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            resolver.stop()
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: IllegalArgumentException) {
                // Discovery never started (onStartDiscoveryFailed) — nothing to stop.
            }
        }
    }

    private fun createResolver(onResolved: (String, DesktopEndpoint) -> Unit): Resolver =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            CallbackResolver(nsd, onResolved)
        } else {
            SequentialResolver(nsd, onResolved)
        }

    private interface Resolver {
        fun resolve(info: NsdServiceInfo)
        fun forget(info: NsdServiceInfo)
        fun stop()
    }

    /**
     * API 34+: one live callback per service; also tracks address changes.
     *
     * Callbacks run inline on NsdManager's own thread (they only touch a small map). Do NOT give
     * this an executor we shut down: unregistering is asynchronous, so NsdManager still posts
     * `onServiceInfoCallbackUnregistered` after [stop], and a terminated executor rejects it with
     * a RejectedExecutionException on the system ConnectivityThread — which kills the app.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private class CallbackResolver(
        private val nsd: NsdManager,
        private val onResolved: (String, DesktopEndpoint) -> Unit,
    ) : Resolver {
        private val inline = Executor(Runnable::run)
        private val callbacks = HashMap<String, NsdManager.ServiceInfoCallback>()
        @Volatile private var stopped = false

        override fun resolve(info: NsdServiceInfo) {
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    if (stopped) return // late delivery after the flow closed
                    val host = updated.hostAddresses.preferredHost() ?: return
                    onResolved(info.serviceName, updated.toEndpoint(host))
                }
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            synchronized(callbacks) {
                if (stopped || callbacks.containsKey(info.serviceName)) return
                callbacks[info.serviceName] = callback
            }
            nsd.registerServiceInfoCallback(info, inline, callback)
        }

        override fun forget(info: NsdServiceInfo) {
            synchronized(callbacks) { callbacks.remove(info.serviceName) }?.let(::unregister)
        }

        override fun stop() {
            val registered = synchronized(callbacks) {
                stopped = true
                callbacks.values.toList().also { callbacks.clear() }
            }
            registered.forEach(::unregister)
        }

        private fun unregister(callback: NsdManager.ServiceInfoCallback) {
            try {
                nsd.unregisterServiceInfoCallback(callback)
            } catch (_: IllegalArgumentException) {
                // Registration had already failed.
            }
        }
    }

    /** API < 34: the platform allows only one resolve at a time, so queue them. */
    private class SequentialResolver(
        private val nsd: NsdManager,
        private val onResolved: (String, DesktopEndpoint) -> Unit,
    ) : Resolver {
        private val queue = ArrayDeque<NsdServiceInfo>()
        private var busy = false
        private var stopped = false

        override fun resolve(info: NsdServiceInfo) = synchronized(this) {
            queue.addLast(info)
            next()
        }

        override fun forget(info: NsdServiceInfo): Unit = synchronized(this) {
            queue.removeAll { it.serviceName == info.serviceName }
        }

        override fun stop() = synchronized(this) {
            stopped = true
            queue.clear()
        }

        private fun next() {
            if (busy || stopped) return
            val info = queue.removeFirstOrNull() ?: return
            busy = true
            @Suppress("DEPRECATION") // replaced by registerServiceInfoCallback on API 34+
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val host = resolved.host?.takeIf { it is Inet4Address }?.hostAddress
                    if (host != null) onResolved(info.serviceName, resolved.toEndpoint(host))
                    done()
                }
                override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) = done()
            })
        }

        private fun done() = synchronized(this) {
            busy = false
            next()
        }
    }

    private companion object {
        const val SERVICE_TYPE = "_mobideck._tcp"
    }
}

/** IPv4 only: the WebSocket URL is built as `ws://host:port`, and LAN companions always have one. */
private fun List<InetAddress>.preferredHost(): String? = firstOrNull { it is Inet4Address }?.hostAddress

private fun NsdServiceInfo.toEndpoint(host: String): DesktopEndpoint {
    fun txt(key: String): String? = attributes[key]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
    return DesktopEndpoint(host = host, port = port, name = txt("name") ?: serviceName, serverId = txt("id"))
}
