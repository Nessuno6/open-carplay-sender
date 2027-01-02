package dev.carplaysender.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.carplaysender.protocol.api.DiscoveredReceiver
import dev.carplaysender.protocol.api.ReceiverDiscovery
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Finds receivers on the phone's current network. */
class NsdReceiverDiscovery(context: Context) : ReceiverDiscovery {
    private val nsd = context.getSystemService(NsdManager::class.java)

    override fun discover(serviceTypes: List<String>): Flow<DiscoveredReceiver> = callbackFlow {
        // NsdManager resolves one service at a time.
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        launch {
            // A service that just disappeared may never resolve; it must not hold up the others.
            for (service in found) withTimeoutOrNull(5_000) { resolve(service) }?.let { send(it) }
        }

        val listeners = serviceTypes.mapNotNull { type ->
            object : NsdManager.DiscoveryListener {
                override fun onServiceFound(service: NsdServiceInfo) { found.trySend(service) }
                override fun onServiceLost(service: NsdServiceInfo) = Unit
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) = Unit
                override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
                override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            }.takeIf { runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, it) }.isSuccess } // refused without network access
        }
        awaitClose { listeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } } }
    }

    @Suppress("DEPRECATION") // the replacement needs API 34
    private suspend fun resolve(service: NsdServiceInfo): DiscoveredReceiver? = suspendCancellableCoroutine { cont ->
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(service: NsdServiceInfo, error: Int) { if (cont.isActive) cont.resume(null) }
            override fun onServiceResolved(service: NsdServiceInfo) {
                val host = service.host?.hostAddress
                val receiver = host?.let {
                    DiscoveredReceiver(service.serviceName, it, service.port,
                        service.attributes.mapValues { (_, value) -> value?.decodeToString().orEmpty() })
                }
                if (cont.isActive) cont.resume(receiver)
            }
        })
    }
}
