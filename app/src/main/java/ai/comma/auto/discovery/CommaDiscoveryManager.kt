package ai.comma.auto.discovery

import ai.comma.auto.webrtc.WebrtcdApiClient
import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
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
import java.util.concurrent.Semaphore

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
     * 2. Android NsdManager mDNS (_ssh._tcp for "comma SSH")
     * 3. UDP 5004 broadcast discovery (CommaView / custom daemon)
     * 4. Gateway, ARP table, common hotspot IPs, and parallel /24 subnet scan on port 5001
     */
    suspend fun discover(
        port: Int = WebrtcdApiClient.DEFAULT_PORT,
        cachedHost: String? = null,
        onProgress: (String) -> Unit = {},
    ): DiscoveredCommaDevice? = withContext(Dispatchers.IO) {
        val localIps = getLocalIpv4Addresses()

        if (!cachedHost.isNullOrBlank() && isSameSubnet24(cachedHost, localIps)) {
            onProgress("Checking cached host $cachedHost:$port...")
            if (apiClient.probeWebrtcd(cachedHost, port, timeoutMs = 800)) {
                return@withContext DiscoveredCommaDevice(cachedHost, "Cached comma ($cachedHost)", "cache")
            }
        }

        // Priority fast candidates: active Wi-Fi gateways, ARP neighbors, common hotspot IPs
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

        // Full /24 subnet sweep across active local Wi-Fi/hotspot subnets
        val subnetHosts = buildSubnetScanList(localIps, exclude = priorityCandidates)
        if (subnetHosts.isNotEmpty()) {
            onProgress("Scanning ${subnetHosts.size} local subnet hosts on port $port...")
            probeBatch(subnetHosts, port, timeoutMs = 450, maxConcurrency = 32)?.let { host ->
                return@withContext DiscoveredCommaDevice(host, "comma ($host)", "subnet-scan")
            }
        }

        null
    }

    fun isSameSubnet24(candidateHost: String, localIps: List<String> = getLocalIpv4Addresses()): Boolean {
        val prefix = subnetPrefix24(candidateHost) ?: return false
        return localIps.any { subnetPrefix24(it) == prefix }
    }

    private suspend fun discoverViaMdns(timeoutMs: Long): DiscoveredCommaDevice? {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val result = CompletableDeferred<DiscoveredCommaDevice?>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName ?: return
                if (!name.startsWith("comma", ignoreCase = true)) return
                @Suppress("DEPRECATION")
                nsdManager.resolveService(
                    serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolved.host?.hostAddress ?: return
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
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (!result.isCompleted) result.complete(null)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        return try {
            nsdManager.discoverServices("_ssh._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            withTimeoutOrNull(timeoutMs) { result.await() }
        } catch (_: Exception) {
            null
        } finally {
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
    }

    private fun discoverViaUdpBroadcast(timeoutMs: Long): DiscoveredCommaDevice? {
        return try {
            DatagramSocket().use { socket ->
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
                val host = recvPacket.address?.hostAddress ?: return null
                val body = String(recvPacket.data, 0, recvPacket.length, StandardCharsets.UTF_8)
                val deviceType = runCatching { JSONObject(body).optString("deviceType", "") }.getOrDefault("")
                val label = if (deviceType.isNotEmpty()) "$deviceType ($host)" else "comma ($host)"
                DiscoveredCommaDevice(host = host, displayName = label, source = "udp-5004")
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun probeBatch(
        hosts: List<String>,
        port: Int,
        timeoutMs: Int,
        maxConcurrency: Int = 16,
    ): String? = coroutineScope {
        val semaphore = Semaphore(maxConcurrency)
        val jobs = hosts.map { host ->
            async(Dispatchers.IO) {
                semaphore.acquire()
                try {
                    if (apiClient.probeWebrtcd(host, port, timeoutMs)) host else null
                } finally {
                    semaphore.release()
                }
            }
        }
        jobs.awaitAll().firstOrNull { it != null }
    }

    private fun getLocalIpv4Addresses(): List<String> {
        val result = ArrayList<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { result.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result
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
        val neighbors = ArrayList<String>()
        try {
            val arpFile = File("/proc/net/arp")
            if (!arpFile.canRead()) return neighbors
            arpFile.readLines().drop(1).forEach { line ->
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.size >= 4 && cols[2] != "0x0" && cols[3] != "00:00:00:00:00:00") {
                    val ip = cols[0]
                    if (subnetPrefix24(ip) != null) {
                        neighbors.add(ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return neighbors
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
        private val BRACKET_REGEX = Regex("""\[(.*?)]""")
        private val COMMON_COMMA_IPS = listOf(
            "192.168.5.1",
            "192.168.43.1",
            "192.168.137.1",
            "10.0.0.1",
        )

        internal fun subnetPrefix24(ip: String): String? {
            val parts = ip.trim().split('.')
            if (parts.size != 4) return null
            if (parts.any { it.toIntOrNull() == null }) return null
            return "${parts[0]}.${parts[1]}.${parts[2]}"
        }

        internal fun extractMdnsDisplayName(serviceName: String, fallback: String): String {
            return BRACKET_REGEX.find(serviceName)?.groupValues?.getOrNull(1) ?: fallback
        }
    }
}
