package dev.carplaysender.transport

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.DatagramTransport
import dev.carplaysender.protocol.api.NetworkBinder
import dev.carplaysender.protocol.api.WifiCredentials
import dev.carplaysender.protocol.net.BlockingStreamTransport
import dev.carplaysender.protocol.net.UdpTransport
import dev.carplaysender.protocol.net.blockingIo
import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.coroutines.resume

/**
 * Joins the head unit's own Wi-Fi without giving up the phone's normal connection, and opens
 * sockets on it. Before [connectToCarAp], sockets use the phone's current network.
 *
 * Wi-Fi Direct groups are joined through the P2P framework, which needs no system prompt; other
 * access points go through a network request, for which Android asks the user to confirm.
 */
class CarNetwork(private val context: Context, private val log: ProtocolLog) : NetworkBinder {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var network: Network? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    /** This phone's address in the Wi-Fi Direct group; binding to it keeps sockets off other networks. */
    private var groupAddress: InetAddress? = null
    private var p2p: Pair<WifiP2pManager, WifiP2pManager.Channel>? = null

    /** The head unit's address on the joined network, when the system knows it. */
    var gatewayHost: String? = null
        private set

    override suspend fun connectToCarAp(credentials: WifiCredentials) {
        release()
        if (credentials.ssid.matches(P2P_SSID)) {
            try {
                joinGroup(credentials)
            } catch (e: IOException) {
                // Some BMW/Mini head units broadcast a normal WPA2 AP whose SSID starts with DIRECT-.
                log.info("WIFI", "Wi-Fi Direct did not connect (${e.message}); trying standard Wi-Fi hotspot")
                release()
                requestAccessPoint(credentials)
            }
        } else {
            requestAccessPoint(credentials)
        }
        log.info("WIFI", "Joined the head unit's network")
    }

    @SuppressLint("MissingPermission")
    private suspend fun joinGroup(credentials: WifiCredentials) {
        val manager = context.getSystemService(WifiP2pManager::class.java) ?: throw IOException("This phone has no Wi-Fi Direct")
        val channel = manager.initialize(context, context.mainLooper, null) ?: throw IOException("Wi-Fi Direct is unavailable")
        if (connectionInfo(manager, channel)?.groupFormed == true) {
            // Android keeps a group alive when the app that joined it is killed. Only that leftover is ours to remove.
            val existing = suspendCancellableCoroutine<WifiP2pGroup?> { cont ->
                manager.requestGroupInfo(channel) { if (cont.isActive) cont.resume(it) }
            }
            if (existing?.networkName != credentials.ssid) {
                channel.close()
                throw IOException("Another Wi-Fi Direct connection is active on this phone")
            }
            log.info("WIFI", "Leaving the group of an earlier session")
            leaveGroup(manager, channel)
            withTimeoutOrNull(5_000) { while (connectionInfo(manager, channel)?.groupFormed == true) delay(100) }
        }
        p2p = manager to channel
        val config = WifiP2pConfig.Builder().setNetworkName(credentials.ssid).setPassphrase(credentials.passphrase).build()
        val failure = suspendCancellableCoroutine<Int?> { cont ->
            manager.connect(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { if (cont.isActive) cont.resume(null) }
                override fun onFailure(reason: Int) { if (cont.isActive) cont.resume(reason) }
            })
        }
        if (failure != null) throw IOException("Wi-Fi Direct refused to connect (reason $failure)")
        val info = withTimeoutOrNull(JOIN_TIMEOUT_MS) {
            var info: WifiP2pInfo?
            while (true) {
                info = connectionInfo(manager, channel)
                if (info?.groupFormed == true && info.groupOwnerAddress != null) break
                delay(250)
            }
            info
        } ?: throw IOException("The head unit's Wi-Fi Direct group did not answer")
        if (info.isGroupOwner) throw IOException("Wi-Fi Direct made this phone the group owner")
        gatewayHost = info.groupOwnerAddress.hostAddress
        // The group forms before its interface is usable. Connecting too early goes out through another network.
        groupAddress = withTimeoutOrNull(ADDRESS_TIMEOUT_MS) {
            var address = localAddressNextTo(info.groupOwnerAddress)
            while (address == null) {
                delay(100)
                address = localAddressNextTo(info.groupOwnerAddress)
            }
            address
        } ?: throw IOException("The head unit's Wi-Fi Direct group assigned no address")
    }

    /** The local address on the same subnet as [peer], if an interface has one. */
    private fun localAddressNextTo(peer: InetAddress): InetAddress? =
        NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .filter { runCatching { it.isUp }.getOrDefault(false) }
            .flatMap { it.interfaceAddresses }
            .firstOrNull { it.address is Inet4Address && samePrefix(it.address.address, peer.address, it.networkPrefixLength.toInt()) }
            ?.address

    private fun samePrefix(a: ByteArray, b: ByteArray, bits: Int): Boolean =
        a.size == b.size && bits > 0 && (0 until bits).all { (a[it / 8].toInt() xor b[it / 8].toInt()) and (0x80 shr it % 8) == 0 }

    private suspend fun connectionInfo(manager: WifiP2pManager, channel: WifiP2pManager.Channel): WifiP2pInfo? =
        suspendCancellableCoroutine { cont ->
            manager.requestConnectionInfo(channel) { if (cont.isActive) cont.resume(it) }
        }

    private suspend fun requestAccessPoint(credentials: WifiCredentials) {
        try {
            requestAccessPointOnce(credentials, hidden = false, includeBssid = !credentials.bssid.isNullOrBlank())
        } catch (firstError: IOException) {
            // Retry with directed hidden-SSID scan and without BSSID pinning: some BMW/Mini
            // head units hide their hotspot SSID or report a base WLAN MAC instead of the AP BSSID.
            log.info("WIFI", "Retrying head unit Wi-Fi with hidden-SSID probe")
            unregisterNetworkCallback()
            try {
                requestAccessPointOnce(credentials, hidden = true, includeBssid = false)
            } catch (_: IOException) {
                throw firstError
            }
        }
    }

    private suspend fun requestAccessPointOnce(
        credentials: WifiCredentials,
        hidden: Boolean,
        includeBssid: Boolean
    ) {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(credentials.ssid)
            .setIsHiddenSsid(hidden)
            .apply { if (credentials.passphrase.isNotEmpty()) setWpa2Passphrase(credentials.passphrase) }
            .apply {
                if (includeBssid) {
                    credentials.bssid?.let { raw ->
                        runCatching { MacAddress.fromString(raw) }.getOrNull()?.let(::setBssid)
                    }
                }
            }
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val available = CompletableDeferred<Network>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { available.complete(network) }
            override fun onUnavailable() { available.completeExceptionally(IOException("Joining the head unit's Wi-Fi was declined or failed")) }
        }
        networkCallback = callback
        log.info("WIFI", "Android will ask to join ${credentials.ssid}${if (hidden) " (hidden probe)" else ""}")
        connectivity.requestNetwork(request, callback, PROMPT_TIMEOUT_MS)
        network = available.await().also { joined ->
            gatewayHost = extractGatewayHost(connectivity.getLinkProperties(joined))
        }
    }

    private fun unregisterNetworkCallback() {
        networkCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        networkCallback = null
        network = null
    }

    private fun extractGatewayHost(props: LinkProperties?): String? {
        if (props == null) return null
        props.dhcpServerAddress?.hostAddress?.let { return it }
        props.routes
            .firstOrNull { route ->
                val gw = route.gateway
                gw is Inet4Address && !gw.isAnyLocalAddress && !gw.isLoopbackAddress
            }
            ?.gateway?.hostAddress?.let { return it }
        return props.dnsServers.firstOrNull { it is Inet4Address }?.hostAddress
    }

    override suspend fun openTcp(host: String, port: Int): ByteStreamTransport {
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        try {
            blockingIo(socket) {
                groupAddress?.let { socket.bind(InetSocketAddress(it, 0)) }
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            }
            socket.tcpNoDelay = true
            return BlockingStreamTransport(socket)
        } catch (e: Throwable) {
            socket.close()
            throw e
        }
    }

    override suspend fun openUdp(bindPort: Int): DatagramTransport =
        UdpTransport(DatagramSocket(InetSocketAddress(groupAddress, bindPort)).also { network?.bindSocket(it) })

    override suspend fun release() {
        unregisterNetworkCallback()
        gatewayHost = null
        groupAddress = null
        p2p?.let { (manager, channel) ->
            leaveGroup(manager, channel)
            channel.close()
        }
        p2p = null
    }

    private suspend fun leaveGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel) = suspendCancellableCoroutine { cont ->
        val done = object : WifiP2pManager.ActionListener {
            override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
            override fun onFailure(reason: Int) { if (cont.isActive) cont.resume(Unit) }
        }
        // removeGroup leaves a formed group; before that, only the attempt can be cancelled.
        manager.requestConnectionInfo(channel) {
            if (it?.groupFormed == true) manager.removeGroup(channel, done) else manager.cancelConnect(channel, done)
        }
    }

    private companion object {
        val P2P_SSID = Regex("DIRECT-[a-zA-Z0-9]{2}.*")
        const val JOIN_TIMEOUT_MS = 15_000L
        const val ADDRESS_TIMEOUT_MS = 10_000L
        const val PROMPT_TIMEOUT_MS = 60_000
        const val CONNECT_TIMEOUT_MS = 10_000
    }
}
