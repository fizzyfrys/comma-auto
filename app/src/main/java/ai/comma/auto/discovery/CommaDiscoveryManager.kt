package ai.comma.auto.discovery

import ai.comma.auto.webrtc.WebrtcdApiClient
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class DiscoveredCommaDevice(
    val host: String,
    val displayName: String,
    val source: String,
)

class CommaDiscoveryManager(
    private val context: Context,
    private val apiClient: WebrtcdApiClient = WebrtcdApiClient(),
) {
    /**
     * Multi-strategy LAN discovery for comma 3 / 3X / 4:
     * 1. Cached host on same /24 subnet
     * 2. Gateway, ARP / ip-neigh neighbors, common hotspot IPs
     * 3. Android NsdManager mDNS (_ssh._tcp for "comma SSH") & UDP 5004 broadcast
     * 4. If [sweep]: prioritized parallel /24 subnet scan on port 5001 (SoftAP/Hotspot ahead of Wi-Fi client; excludes Wireless AA P2P & cellular)
     */
    suspend fun discover(
        port: Int = WebrtcdApiClient.DEFAULT_PORT,
        cachedHost: String? = null,
        sweep: Boolean = true,
        onProgress: (String) -> Unit = {},
    ): DiscoveredCommaDevice? = withContext(Dispatchers.IO) {
        val localIps = getLocalIpv4Addresses()
        apiClient.lockedHost = null

        if (!cachedHost.isNullOrBlank() && isSameSubnet24(cachedHost, localIps)) {
            onProgress("Checking cached host $cachedHost:$port...")
            if (apiClient.probeWebrtcdAsync(cachedHost, port, timeoutMs = 800)) {
                return@withContext DiscoveredCommaDevice(cachedHost, "Cached comma ($cachedHost)", "cache")
            }
        }

        // Priority fast candidates: active Wi-Fi gateways, ARP/neigh neighbors, common hotspot IPs
        val priorityCandidates = LinkedHashSet<String>()
        getGatewayIps().forEach { priorityCandidates.add(it) }
        readArpNeighbors().forEach { priorityCandidates.add(it) }
        COMMON_COMMA_IPS.forEach { priorityCandidates.add(it) }
        priorityCandidates.removeAll(localIps.toSet())

        if (priorityCandidates.isNotEmpty()) {
            onProgress("Probing ${priorityCandidates.size} gateway/ARP/hotspot candidates...")
            probeBatch(priorityCandidates.toList(), port, timeoutMs = 700)?.let { host ->
                return@withContext DiscoveredCommaDevice(host, "comma ($host)", "fast-probe")
            }
        }

        // Run mDNS and UDP discovery concurrently with short timeout
        onProgress("Listening for mDNS (_ssh._tcp) & UDP discovery...")
        val mdnsAndUdp = coroutineScope {
            val mdnsDeferred = async { discoverViaMdns(timeoutMs = 2800L) }
            val udpDeferred = async { discoverViaUdpBroadcast(timeoutMs = 1500L) }

            val firstResult = select<DiscoveredCommaDevice?> {
                mdnsDeferred.onAwait { it }
                udpDeferred.onAwait { it }
            }
            if (firstResult != null) {
                mdnsDeferred.cancel()
                udpDeferred.cancel()
                return@coroutineScope firstResult
            }
            mdnsDeferred.await() ?: udpDeferred.await()
        }
        if (mdnsAndUdp != null) {
            return@withContext mdnsAndUdp
        }

        // Full /24 subnet sweep across prioritized LAN/hotspot subnets (excluding Wireless AA P2P & cellular)
        val subnetHosts = if (sweep) buildSubnetScanList(localIps, exclude = priorityCandidates) else emptyList()
        if (subnetHosts.isNotEmpty()) {
            onProgress("Scanning ${subnetHosts.size} local subnet hosts on port $port...")
            probeBatch(subnetHosts, port, timeoutMs = 450, maxConcurrency = 32)?.let { host ->
                return@withContext DiscoveredCommaDevice(host, "comma ($host)", "subnet-scan")
            }
        }

        // Nothing answered to our key, but something asked for one: connect to it so the error says so.
        apiClient.lockedHost?.let { DiscoveredCommaDevice(it, "comma ($it)", "locked") }
    }

    /** Looks only at the comma's own address, or only at the phone-made link, and never at other networks. */
    suspend fun discoverOnLink(link: DirectLink, port: Int, cachedHost: String?): DiscoveredCommaDevice? = withContext(Dispatchers.IO) {
        apiClient.lockedHost = null
        val hosts = linkHosts(link, cachedHost)
        // The last known address first, on its own, so that a busy scan cannot hide it
        val host = probeBatch(hosts.take(1), port, timeoutMs = 1200)
            ?: probeBatch(hosts.drop(1), port, timeoutMs = 700, maxConcurrency = 32)
        host?.let { DiscoveredCommaDevice(it, "comma ($it)", "direct link") }
            ?: apiClient.lockedHost?.let { DiscoveredCommaDevice(it, "comma ($it)", "locked") }
    }

    /** Names of every interface with any address, or null when Android does not say. */
    fun interfacesInUse(): List<String>? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList()?.filter { it.isUp && it.inetAddresses.hasMoreElements() }?.map { it.name }
    }.getOrNull()

    fun selectBestLanIpv4(): String? = selectBestLanIpv4(collectInterfaceIpv4Pairs())

    fun detectNetworkTopologySummary(): String = detectNetworkTopologySummary(collectInterfaceIpv4Pairs())

    fun isSameSubnet24(candidateHost: String, localIps: List<String> = getLocalIpv4Addresses()): Boolean {
        val prefix = subnetPrefix24(candidateHost) ?: return false
        return localIps.any { subnetPrefix24(it) == prefix }
    }

    fun isOnUsbCable(host: String): Boolean = isOnUsbCable(host, collectInterfaceIpv4Pairs())

    fun isOnHotspot(host: String): Boolean = isOnHotspot(host, collectInterfaceIpv4Pairs(), joinedInterfaces())

    /** Interfaces with which this phone is a guest, so not its own hotspot. Some phones join a second Wi-Fi with "wlan1". */
    private fun joinedInterfaces(): Set<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptySet()
        @Suppress("DEPRECATION") // the replacement is a callback, and this is needed at once
        return cm.allNetworks
            .filter { cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }
            .mapNotNullTo(HashSet()) { cm.getLinkProperties(it)?.interfaceName }
    }

    private suspend fun discoverViaMdns(timeoutMs: Long): DiscoveredCommaDevice? {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val result = CompletableDeferred<DiscoveredCommaDevice?>()
        val discoveryStarted = AtomicBoolean(false)
        val resolving = AtomicBoolean(false)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                discoveryStarted.set(true)
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName ?: return
                if (!name.startsWith("comma", ignoreCase = true) || result.isCompleted) return
                if (!resolving.compareAndSet(false, true)) return
                try {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                resolving.set(false)
                            }

                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                resolving.set(false)
                                @Suppress("DEPRECATION")
                                val addr = resolved.host ?: return
                                val host = addr.hostAddress ?: return
                                if (host.contains('%')) return
                                if (addr !is Inet4Address && addr.isLinkLocalAddress) return
                                if (!result.isCompleted) {
                                    result.complete(
                                        DiscoveredCommaDevice(
                                            host = host,
                                            displayName = extractMdnsDisplayName(resolved.serviceName, host),
                                            source = "mDNS",
                                        ),
                                    )
                                }
                            }
                        },
                    )
                } catch (_: Exception) {
                    resolving.set(false)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) {
                discoveryStarted.set(false)
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                discoveryStarted.set(false)
                if (!result.isCompleted) result.complete(null)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                discoveryStarted.set(false)
            }
        }

        return try {
            nsdManager.discoverServices("_ssh._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            discoveryStarted.set(true)
            withTimeoutOrNull(timeoutMs) { result.await() }
        } catch (_: Exception) {
            null
        } finally {
            if (discoveryStarted.getAndSet(false)) {
                try {
                    nsdManager.stopServiceDiscovery(listener)
                } catch (_: Exception) {
                }
            }
        }
    }

    private suspend fun discoverViaUdpBroadcast(timeoutMs: Long): DiscoveredCommaDevice? =
        withContext(Dispatchers.IO) {
            try {
                DatagramSocket().use { socket ->
                    val reg = coroutineContext[Job]?.invokeOnCompletion {
                        runCatching { socket.close() }
                    }
                    try {
                        socket.broadcast = true
                        socket.soTimeout = timeoutMs.toInt()
                        val probeBytes = "COMMAVIEW_DISCOVER_V1".toByteArray(StandardCharsets.UTF_8)
                        val packet = DatagramPacket(
                            probeBytes,
                            probeBytes.size,
                            InetAddress.getByName("255.255.255.255"),
                            5004,
                        )
                        socket.send(packet)

                        val recvBuf = ByteArray(1024)
                        val recvPacket = DatagramPacket(recvBuf, recvBuf.size)
                        socket.receive(recvPacket)
                        val host = recvPacket.address?.hostAddress ?: return@withContext null
                        val body = String(recvPacket.data, 0, recvPacket.length, StandardCharsets.UTF_8)
                        val deviceType = runCatching { JSONObject(body).optString("deviceType", "") }.getOrDefault("")
                        val label = if (deviceType.isNotEmpty()) "$deviceType ($host)" else "comma ($host)"
                        DiscoveredCommaDevice(host = host, displayName = label, source = "udp-5004")
                    } finally {
                        reg?.dispose()
                    }
                }
            } catch (_: Exception) {
                null
            }
        }

    internal suspend fun probeBatch(
        hosts: List<String>,
        port: Int,
        timeoutMs: Int,
        maxConcurrency: Int = 16,
    ): String? = coroutineScope {
        if (hosts.isEmpty()) return@coroutineScope null
        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
        val winner = CompletableDeferred<String?>()
        val batchJob = Job(coroutineContext[Job])
        batchJob.invokeOnCompletion {
            if (!winner.isCompleted) winner.complete(null)
        }
        val remaining = AtomicInteger(hosts.size)

        for (host in hosts) {
            if (winner.isCompleted) break
            launch(batchJob + Dispatchers.IO) {
                try {
                    semaphore.withPermit {
                        if (isActive && !winner.isCompleted && apiClient.probeWebrtcdAsync(host, port, timeoutMs)) {
                            if (winner.complete(host)) {
                                batchJob.cancel()
                            }
                        }
                    }
                } finally {
                    if (remaining.decrementAndGet() == 0 && !winner.isCompleted) {
                        winner.complete(null)
                    }
                }
            }
        }

        try {
            winner.await()
        } finally {
            batchJob.cancel()
        }
    }

    private fun collectInterfaceIpv4Pairs(): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { ip -> result.add(iface.name to ip) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun getLocalIpv4Addresses(): List<String> {
        return collectInterfaceIpv4Pairs()
            .filterNot { (name, _) -> isExcludedInterface(name) }
            .sortedBy { (name, _) -> interfacePriority(name) }
            .map { it.second }
            .distinct()
    }

    private fun getGatewayIps(): List<String> {
        val gateways = ArrayList<String>()
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return gateways
            val network = cm.activeNetwork ?: return gateways
            val linkProps = cm.getLinkProperties(network) ?: return gateways
            for (route in linkProps.routes) {
                val gw = route.gateway
                if (gw is Inet4Address && !gw.isAnyLocalAddress && !gw.isLoopbackAddress) {
                    gw.hostAddress?.let { gateways.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        return gateways
    }

    private fun readArpNeighbors(): List<String> {
        val neighbors = LinkedHashSet<String>()
        try {
            val arpFile = File("/proc/net/arp")
            if (arpFile.canRead()) {
                arpFile.readLines().drop(1).forEach { line ->
                    val cols = line.trim().split(Regex("\\s+"))
                    if (cols.size >= 4 && cols[2] != "0x0" && cols[3] != "00:00:00:00:00:00") {
                        val ip = cols[0]
                        if (subnetPrefix24(ip) != null) {
                            neighbors.add(ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (neighbors.isEmpty()) {
            readIpNeighFallback().forEach { neighbors.add(it) }
        }
        return neighbors.toList()
    }

    private fun readIpNeighFallback(): List<String> {
        val out = ArrayList<String>()
        var proc: Process? = null
        try {
            proc = ProcessBuilder("ip", "neigh", "show").redirectErrorStream(true).start()
            val lines = proc.inputStream.bufferedReader().readLines()
            proc.waitFor(2, TimeUnit.SECONDS)
            for (line in lines) {
                if (line.contains("FAILED", ignoreCase = true) || line.contains("INCOMPLETE", ignoreCase = true)) {
                    continue
                }
                val ip = line.trim().split(Regex("\\s+")).firstOrNull() ?: continue
                if (subnetPrefix24(ip) != null && !ip.startsWith("127.")) {
                    out.add(ip)
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { proc?.destroyForcibly() }
        }
        return out
    }

    private fun buildSubnetScanList(localIps: List<String>, exclude: Set<String>): List<String> {
        val hosts = LinkedHashSet<String>()
        val prefixes = localIps.mapNotNull { subnetPrefix24(it) }.distinct()
        for (prefix in prefixes) {
            for (hostOctet in 1..254) {
                val candidate = "$prefix.$hostOctet"
                if (candidate !in localIps && candidate !in exclude) {
                    hosts.add(candidate)
                }
            }
        }
        return hosts.toList()
    }

    companion object {
        internal fun linkHosts(link: DirectLink, cachedHost: String?): List<String> {
            link.commaHost?.let { return listOf(it) }
            val prefix = subnetPrefix24(link.phoneAddress) ?: return emptyList()
            val known = cachedHost?.takeIf { subnetPrefix24(it) == prefix }
            return (listOfNotNull(known) + (1..254).map { "$prefix.$it" }).distinct() - link.phoneAddress
        }

        private val BRACKET_REGEX = Regex("""\[(.*?)]""")
        private val COMMON_COMMA_IPS = listOf(
            "192.168.5.1",
            "192.168.43.1",
            "192.168.137.1",
            "10.0.0.1",
        )

        private val USB_INTERFACES = listOf("rndis", "usb", "ncm")

        internal fun isExcludedInterface(name: String): Boolean {
            val n = name.lowercase()
            return n == "lo" ||
                n.startsWith("rmnet") ||
                n.startsWith("v4-rmnet") ||
                n.startsWith("ccmni") ||
                n.startsWith("pdp") ||
                n.startsWith("qmi") ||
                n.startsWith("wwan") ||
                n.startsWith("tun") ||
                n.startsWith("ppp") ||
                n.startsWith("wg") ||
                n.startsWith("tap") ||
                n.startsWith("p2p")
        }

        /** False also when another network of this phone has the same addresses, because then nobody can tell. */
        internal fun isOnUsbCable(host: String, interfaces: List<Pair<String, String>>): Boolean {
            val prefix = subnetPrefix24(host) ?: return false
            val near = interfaces.filter { (_, ip) -> subnetPrefix24(ip) == prefix }
            return near.isNotEmpty() && near.all { (name, _) -> USB_INTERFACES.any { name.lowercase().startsWith(it) } }
        }

        /** Also false when nobody can tell, like [isOnUsbCable]. */
        internal fun isOnHotspot(host: String, interfaces: List<Pair<String, String>>, joined: Set<String> = emptySet()): Boolean {
            val prefix = subnetPrefix24(host) ?: return false
            val near = interfaces.filter { (_, ip) -> subnetPrefix24(ip) == prefix }.map { it.first }
            return near.isNotEmpty() &&
                near.all { name -> name !in joined && interfacePriority(name) == 0 && USB_INTERFACES.none { name.lowercase().startsWith(it) } }
        }

        internal fun interfacePriority(name: String): Int {
            val n = name.lowercase()
            return when {
                n.startsWith("swlan") ||
                    n.startsWith("ap") ||
                    n == "wlan1" ||
                    n == "wlan2" ||
                    n.startsWith("rndis") ||
                    n.startsWith("usb") ||
                    n.startsWith("ncm") -> 0
                n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("en") -> 1
                else -> 2
            }
        }

        internal fun selectBestLanIpv4(interfaces: List<Pair<String, String>>): String? {
            return interfaces
                .filterNot { (name, _) -> isExcludedInterface(name) }
                .sortedBy { (name, _) -> interfacePriority(name) }
                .firstOrNull()
                ?.second
        }

        internal fun detectNetworkTopologySummary(interfaces: List<Pair<String, String>>): String {
            val hasP2p = interfaces.any { (name, _) -> name.lowercase().startsWith("p2p") }
            val lanIfaces = interfaces
                .filterNot { (name, _) -> isExcludedInterface(name) }
                .sortedBy { (name, _) -> interfacePriority(name) }
            val hotspot = lanIfaces.firstOrNull { (name, _) -> interfacePriority(name) == 0 }
            val wifiLan = lanIfaces.firstOrNull { (name, _) -> interfacePriority(name) == 1 }
            val vpn = interfaces.firstOrNull { (name, _) ->
                val n = name.lowercase()
                n.startsWith("tun") || n.startsWith("wg") || n.startsWith("ppp")
            }

            return when {
                hasP2p && hotspot != null -> "Wireless AA + Phone Hotspot (STA+AP on ${hotspot.first})"
                hotspot != null -> "Phone Hotspot / Tether (${hotspot.first})"
                hasP2p && wifiLan == null && vpn == null ->
                    "Wireless AA P2P only — enable Phone Hotspot (STA+AP) or use Wired USB AA / VPN"
                hasP2p && wifiLan != null -> "Wireless AA P2P + Wi-Fi (${wifiLan.first})"
                wifiLan != null -> "Wi-Fi / LAN (${wifiLan.first})"
                vpn != null -> "VPN / Tailscale (${vpn.first})"
                else -> "No local Wi-Fi / Hotspot detected"
            }
        }

        internal fun subnetPrefix24(ip: String): String? {
            val parts = ip.trim().split('.')
            if (parts.size != 4) return null
            for (part in parts) {
                val octet = part.toIntOrNull() ?: return null
                if (octet !in 0..255) return null
            }
            return "${parts[0]}.${parts[1]}.${parts[2]}"
        }

        internal fun extractMdnsDisplayName(serviceName: String, fallback: String): String {
            return BRACKET_REGEX.find(serviceName)?.groupValues?.getOrNull(1) ?: fallback
        }
    }
}
