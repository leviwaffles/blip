package com.blip.scan

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.system.ErrnoException
import android.util.Log
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
import com.blip.data.ScanIntensity
import com.blip.model.AddressKind
import com.blip.model.DeviceSource
import com.blip.model.DeviceType
import com.blip.model.Fact
import com.blip.model.FactSection
import com.blip.system.ScanSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.TreeSet
import kotlin.coroutines.resume

/**
 * Finds devices on the Wi-Fi network this phone is connected to, and only that one, using mDNS,
 * SSDP/UPnP and a slow ICMP ping sweep. There is no port scanning. Every socket is bound to the
 * Wi-Fi network, so discovery stays local even when a VPN is active.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class LanScanner(context: Context, private val diagnostics: ScanDiagnostics) : Scanner {
    private val app = context.applicationContext
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val wifi = app.getSystemService(WifiManager::class.java)
    private val nsd = app.getSystemService(NsdManager::class.java)

    override val source = ScanSource.LAN

    private data class WifiLink(
        val network: Network,
        val ip: Inet4Address,
        val prefix: Int,
        val gateway: Inet4Address?,
        val dns: Inet4Address?,
        val key: String,
    ) {
        val ipInt = LanParsing.ipToInt(ip.address)
        fun contains(address: Inet4Address) = LanParsing.inSubnet(LanParsing.ipToInt(address.address), ipInt, prefix)
    }

    private class Host(val ip: String) {
        var hostname: String? = null
        var instanceName: String? = null
        var friendlyName: String? = null
        var model: String? = null
        var manufacturer: String? = null
        var upnpType: String? = null
        var server: String? = null
        val services = TreeSet<String>()
        val seenVia = TreeSet<String>()
    }

    private inner class HostTable(val link: WifiLink, val emit: (Observation) -> Unit) {
        private val hosts = HashMap<String, Host>()

        fun update(ip: String, via: String, change: Host.() -> Unit = {}) {
            if (ip == link.ip.hostAddress) return
            val observation = synchronized(hosts) {
                val host = hosts.getOrPut(ip) { Host(ip) }
                host.seenVia += via
                host.change()
                host.toObservation(link)
            }
            emit(observation)
        }

        fun needsHostname(ip: String): Boolean = synchronized(hosts) { hosts[ip]?.hostname == null }
    }

    override fun observe(intensity: ScanIntensity): Flow<Observation> = callbackFlow {
        val manager = connectivity
        if (manager == null) {
            close()
            return@callbackFlow
        }
        val links = MutableStateFlow<WifiLink?>(null)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                links.value = linkFrom(network, properties)
            }

            override fun onLost(network: Network) {
                if (links.value?.network == network) links.value = null
            }
        }
        manager.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            callback,
        )
        val runner = launch {
            links.collectLatest { link ->
                if (link == null) return@collectLatest
                val table = HostTable(link) { trySend(it) }
                link.gateway?.hostAddress?.let { table.update(it, "Gateway") }
                coroutineScope {
                    launch { guarded("mDNS") { runMdns(link, table) } }
                    launch { guarded("SSDP") { runSsdp(link, table, intensity) } }
                    launch { guarded("ping sweep") { runPingSweep(link, table, intensity) } }
                }
            }
        }
        awaitClose {
            runner.cancel()
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }.buffer(256, BufferOverflow.DROP_OLDEST)

    /** One discovery method failing must not stop the other two. */
    private suspend fun guarded(method: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: VpnCarriesLocalTraffic) {
            Log.w("Blip", "Network discovery: $method skipped, a VPN carries local traffic")
            diagnostics.fail(source, "A VPN is carrying local traffic, so SSDP and ping discovery are off.")
        } catch (error: Exception) {
            Log.w("Blip", "Network discovery: $method failed", error)
            diagnostics.fail(source, "Part of network discovery is unavailable.")
        }
    }

    private fun linkFrom(network: Network, properties: LinkProperties): WifiLink? {
        val address = properties.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        val ip = address.address as Inet4Address
        val gateway = properties.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway as? Inet4Address
        val dns = properties.dnsServers.filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }
        val ssid = runCatching { wifi?.connectionInfo?.ssid }.getOrNull()?.takeIf { it != WifiManager.UNKNOWN_SSID }
        val base = LanParsing.ipToInt(ip.address) and (-1 shl (32 - address.prefixLength))
        val key = (ssid ?: LanParsing.intToIp(base)).hashCode().toUInt().toString(16)
        return WifiLink(network, ip, address.prefixLength, gateway, dns, key)
    }

    private fun Host.toObservation(link: WifiLink): Observation {
        val isGateway = ip == link.gateway?.hostAddress
        val labels = services.map { LanParsing.SERVICE_LABELS[it] ?: it }
        val facts = buildList {
            add(Fact("IP address", ip, copyable = true))
            hostname?.let { add(Fact("Hostname", it, copyable = true)) }
            if (isGateway) add(Fact("Role", "Your network's gateway"))
            manufacturer?.let { add(Fact("Manufacturer", it)) }
            model?.let { add(Fact("Model", it)) }
            upnpType?.let { add(Fact("UPnP type", it)) }
            server?.let { add(Fact("Server", it)) }
            if (labels.isNotEmpty()) add(Fact("Services", labels.joinToString(", ")))
            add(Fact("Found by", seenVia.joinToString(", ")))
        }
        return Observation(
            id = "lan:${link.key}:$ip",
            source = DeviceSource.LAN,
            name = friendlyName ?: instanceName ?: hostname,
            type = null,
            address = ip,
            addressKind = AddressKind.UNKNOWN,
            rssi = null,
            timeMs = System.currentTimeMillis(),
            raw = buildMap {
                put("ip", ip)
                hostname?.let { put("hostname", it) }
                friendlyName?.let { put("friendly_name", it) }
                manufacturer?.let { put("manufacturer", it) }
                model?.let { put("model", it) }
                upnpType?.let { put("upnp_type", it) }
                if (services.isNotEmpty()) put("services", services.joinToString(","))
                put("found_by", seenVia.joinToString(","))
            },
            guess = LanParsing.guess(services, upnpType, isGateway),
            sections = listOf(FactSection("Network", facts)),
        )
    }

    // mDNS. Android allows only a few discoveries at once per app, so types run in small batches.

    private suspend fun runMdns(link: WifiLink, table: HostTable) {
        val manager = nsd ?: return
        val batches = LanParsing.SERVICE_LABELS.keys.toList().chunked(MDNS_BATCH)
        while (currentCoroutineContext().isActive) {
            for (batch in batches) {
                val found = Channel<Pair<String, NsdServiceInfo>>(64, BufferOverflow.DROP_OLDEST)
                val listeners = batch.map { type ->
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onServiceFound(info: NsdServiceInfo) {
                            found.trySend(type to info)
                        }

                        override fun onServiceLost(info: NsdServiceInfo) = Unit
                        override fun onDiscoveryStarted(serviceType: String) = Unit
                        override fun onDiscoveryStopped(serviceType: String) = Unit
                        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                    }
                    runCatching { manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
                    listener
                }
                try {
                    withTimeoutOrNull(MDNS_BATCH_MS) {
                        for ((type, info) in found) {
                            resolve(manager, info)?.let { applyMdns(it, type, link, table) }
                        }
                    }
                } finally {
                    listeners.forEach { runCatching { manager.stopServiceDiscovery(it) } }
                    found.close()
                }
            }
            delay(MDNS_PAUSE_MS)
        }
    }

    private suspend fun resolve(manager: NsdManager, info: NsdServiceInfo): NsdServiceInfo? =
        withTimeoutOrNull(MDNS_RESOLVE_MS) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(service: NsdServiceInfo, errorCode: Int) {
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun onServiceResolved(service: NsdServiceInfo) {
                        if (continuation.isActive) continuation.resume(service)
                    }
                }
                try {
                    manager.resolveService(info, listener)
                } catch (_: RuntimeException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }

    private fun applyMdns(info: NsdServiceInfo, type: String, link: WifiLink, table: HostTable) {
        val address = info.host as? Inet4Address ?: return
        if (!link.contains(address)) return
        val ip = address.hostAddress ?: return
        val attributes = info.attributes.orEmpty()
        fun text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
            attributes[key]?.let { LanParsing.cleanText(String(it, Charsets.UTF_8)) }
        }
        table.update(ip, "mDNS") {
            services += type
            instanceName = LanParsing.cleanText(info.serviceName) ?: instanceName
            text("fn")?.let { friendlyName = it }
            text("md", "model", "am", "ty", "product")?.let { model = it }
            text("manufacturer", "usb_MFG")?.let { manufacturer = it }
        }
    }

    // SSDP. The description is fetched once per device, only from the device that answered.

    private suspend fun runSsdp(link: WifiLink, table: HostTable, intensity: ScanIntensity) {
        val fetched = HashSet<String>()
        while (currentCoroutineContext().isActive) {
            val replies = ArrayList<Pair<String, Map<String, String>>>()
            DatagramSocket().use { socket ->
                val target = InetAddress.getByName(SSDP_GROUP)
                keepOnWifi(link, target) { link.network.bindSocket(socket) }
                socket.soTimeout = SSDP_POLL_MS
                val bytes = SSDP_SEARCH.toByteArray(Charsets.US_ASCII)
                repeat(2) { socket.send(DatagramPacket(bytes, bytes.size, target, SSDP_PORT)) }
                val deadline = System.currentTimeMillis() + SSDP_LISTEN_MS
                val buffer = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    currentCoroutineContext().ensureActive()
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    }
                    val sender = packet.address as? Inet4Address ?: continue
                    if (!link.contains(sender)) continue
                    val headers = LanParsing.ssdpHeaders(String(packet.data, 0, packet.length, Charsets.UTF_8))
                    if (headers.isNotEmpty()) replies += (sender.hostAddress ?: continue) to headers
                }
            }
            for ((ip, headers) in replies.distinctBy { it.first to it.second["LOCATION"] }) {
                table.update(ip, "SSDP") { server = LanParsing.cleanText(headers["SERVER"]) ?: server }
                val description = LanParsing.safeDescriptionTarget(headers["LOCATION"], ip) ?: continue
                if (!fetched.add(ip + description.pathAndQuery) || fetched.size > MAX_DESCRIPTIONS) continue
                val info = fetchDescription(link, description)?.let(LanParsing::parseUpnp) ?: continue
                table.update(ip, "UPnP") {
                    info.friendlyName?.let { friendlyName = it }
                    info.manufacturer?.let { manufacturer = it }
                    listOfNotNull(info.modelName, info.modelNumber).joinToString(" ").takeIf { it.isNotEmpty() }
                        ?.let { model = it }
                    info.deviceType?.let { upnpType = it }
                }
                delay(SSDP_FETCH_GAP_MS)
            }
            delay(discoveryInterval(intensity))
        }
    }

    /** A small HTTP GET over a socket bound to Wi-Fi, capped in time and size. */
    private fun fetchDescription(link: WifiLink, target: HttpTarget): String? = runCatching {
        java.net.Socket().use { socket ->
            keepOnWifi(link, InetAddress.getByName(target.host)) { link.network.bindSocket(socket) }
            socket.soTimeout = HTTP_TIMEOUT_MS
            socket.connect(InetSocketAddress(target.host, target.port), HTTP_TIMEOUT_MS)
            val request = "GET ${target.pathAndQuery} HTTP/1.0\r\nHost: ${target.host}:${target.port}\r\n" +
                "Accept: text/xml\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(request.toByteArray(Charsets.US_ASCII))
                flush()
            }
            val input = socket.getInputStream()
            val buffer = ByteArray(MAX_DESCRIPTION_BYTES)
            val deadline = System.currentTimeMillis() + HTTP_TOTAL_MS
            var used = 0
            while (used < buffer.size && System.currentTimeMillis() < deadline) {
                val read = input.read(buffer, used, buffer.size - used)
                if (read < 0) break
                used += read
            }
            String(buffer, 0, used, Charsets.UTF_8)
        }
    }.getOrNull()

    // Ping sweep: one small ICMP echo per address, spaced out, then reverse DNS for those answering.

    private suspend fun runPingSweep(link: WifiLink, table: HostTable, intensity: ScanIntensity) {
        while (currentCoroutineContext().isActive) {
            val responders = sweepOnce(link)
            for (ip in responders) table.update(ip, "Ping")
            val dns = link.dns
            if (dns != null) {
                for (ip in responders) {
                    currentCoroutineContext().ensureActive()
                    if (!table.needsHostname(ip)) continue
                    reverseLookup(link, dns, ip)?.let { name -> table.update(ip, "Reverse DNS") { hostname = name } }
                    delay(DNS_GAP_MS)
                }
            }
            delay(discoveryInterval(intensity))
        }
    }

    private suspend fun sweepOnce(link: WifiLink): Set<String> {
        val responders = HashSet<String>()
        val socket = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
        try {
            val probe = link.gateway ?: InetAddress.getByName(LanParsing.intToIp(LanParsing.sweepTargets(link.ipInt, link.prefix).first()))
            keepOnWifi(link, probe) { link.network.bindSocket(socket) }
            // A tiny receive timeout makes each read return at once when nothing is waiting.
            Os.setsockoptTimeval(socket, OsConstants.SOL_SOCKET, OsConstants.SO_RCVTIMEO, StructTimeval.fromMillis(2))
            val targets = LanParsing.sweepTargets(link.ipInt, link.prefix)
            val reply = ByteArray(128)
            fun drain() {
                while (true) {
                    val from = InetSocketAddress(0)
                    try {
                        val length = Os.recvfrom(socket, reply, 0, reply.size, 0, from)
                        if (length > 0 && reply[0].toInt() == 0) {
                            (from.address as? Inet4Address)?.hostAddress?.let(responders::add)
                        }
                    } catch (_: ErrnoException) {
                        return
                    }
                }
            }
            targets.forEachIndexed { index, target ->
                currentCoroutineContext().ensureActive()
                val echo = byteArrayOf(
                    8, 0, 0, 0, 0, 0, (index ushr 8).toByte(), index.toByte(),
                    'B'.code.toByte(), 'L'.code.toByte(), 'I'.code.toByte(), 'P'.code.toByte(),
                )
                val address = InetAddress.getByName(LanParsing.intToIp(target))
                runCatching { Os.sendto(socket, echo, 0, echo.size, 0, address, 0) }
                drain()
                delay(PING_GAP_MS)
            }
            repeat(PING_FINAL_POLLS) {
                delay(PING_FINAL_POLL_MS)
                drain()
            }
        } finally {
            runCatching { Os.close(socket) }
        }
        return responders
    }

    /** Asks only the DNS server on this network, so local names never leave it. */
    private fun reverseLookup(link: WifiLink, dns: Inet4Address, ip: String): String? = runCatching {
        DatagramSocket().use { socket ->
            keepOnWifi(link, dns) { link.network.bindSocket(socket) }
            socket.soTimeout = DNS_TIMEOUT_MS
            val id = (System.nanoTime() and 0xFFFF).toInt()
            val query = LanParsing.buildPtrQuery(id, InetAddress.getByName(ip).address)
            socket.send(DatagramPacket(query, query.size, dns, 53))
            val buffer = ByteArray(512)
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            if (packet.address != dns) null else LanParsing.parsePtrAnswer(buffer.copyOf(packet.length), id)
        }
    }.getOrNull()

    /**
     * Pins a socket to Wi-Fi. A VPN that doesn't allow bypassing makes pinning fail with EPERM;
     * then an ordinary socket is used only if the system would already send traffic for
     * [destination] out of this phone's Wi-Fi address. If the VPN would carry it, the original
     * error is thrown and that method is skipped, so discovery never goes through the VPN.
     */
    private inline fun keepOnWifi(link: WifiLink, destination: InetAddress, pin: () -> Unit) {
        try {
            pin()
        } catch (error: java.io.IOException) {
            if (!routesOverWifi(link, destination)) throw VpnCarriesLocalTraffic(error)
        }
    }

    /** Connecting a UDP socket sends nothing; it only asks the system which route it would use. */
    private fun routesOverWifi(link: WifiLink, destination: InetAddress): Boolean = runCatching {
        DatagramSocket().use { probe ->
            probe.connect(destination, PROBE_PORT)
            probe.localAddress == link.ip
        }
    }.getOrDefault(false)

    private fun discoveryInterval(intensity: ScanIntensity): Long = when (intensity) {
        ScanIntensity.BATTERY_SAVER -> 15L * 60_000L
        ScanIntensity.BALANCED -> 5L * 60_000L
        ScanIntensity.MAX -> 2L * 60_000L
    }

    private class VpnCarriesLocalTraffic(cause: Throwable) : java.io.IOException(cause)

    private companion object {
        const val PROBE_PORT = 9
        const val MDNS_BATCH = 6
        const val MDNS_BATCH_MS = 10_000L
        const val MDNS_RESOLVE_MS = 3_000L
        const val MDNS_PAUSE_MS = 90_000L
        const val SSDP_GROUP = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val SSDP_POLL_MS = 500
        const val SSDP_LISTEN_MS = 4_000L
        const val SSDP_FETCH_GAP_MS = 200L
        const val SSDP_SEARCH = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n"
        const val HTTP_TIMEOUT_MS = 1_500
        const val HTTP_TOTAL_MS = 3_000L
        const val MAX_DESCRIPTION_BYTES = 64 * 1024
        const val MAX_DESCRIPTIONS = 128
        const val PING_GAP_MS = 60L
        const val PING_FINAL_POLLS = 8
        const val PING_FINAL_POLL_MS = 150L
        const val DNS_TIMEOUT_MS = 800
        const val DNS_GAP_MS = 80L
    }
}
