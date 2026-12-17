package com.onvifviewer.onvif

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A camera found on the LAN. Credentials are still needed to actually use it. */
data class DiscoveredCamera(
    val host: String,
    val port: Int,
    val name: String? = null,
    val hardware: String? = null,
    val viaWsDiscovery: Boolean = false,
    val viaPortScan: Boolean = false,
) {
    fun mergedWith(other: DiscoveredCamera) = copy(
        // A WS-Discovery XAddr port is authoritative over a port-scan guess.
        port = if (viaWsDiscovery) port else other.port,
        name = name ?: other.name,
        hardware = hardware ?: other.hardware,
        viaWsDiscovery = viaWsDiscovery || other.viaWsDiscovery,
        viaPortScan = viaPortScan || other.viaPortScan,
    )
}

/** An IPv4 LAN this phone is on (Wi-Fi/Ethernet). VPN/CGNAT ranges like Tailscale's 100.x are excluded. */
data class LocalNetwork(
    val interfaceName: String,
    val address: Inet4Address,
    val prefixLength: Int,
) {
    private val ip: Int get() = address.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }

    /** Scanned prefix: the real one, but never wider than /24 (254 hosts). */
    val scanPrefix: Int get() = prefixLength.coerceIn(24, 30)

    val cidr: String
        get() {
            val mask = -1 shl (32 - scanPrefix)
            return "${intToIp(ip and mask)}/$scanPrefix"
        }

    /** Every usable host in the scanned range, except this phone. */
    fun scanHosts(): List<String> {
        val mask = -1 shl (32 - scanPrefix)
        val network = ip and mask
        val size = 1 shl (32 - scanPrefix)
        return (1 until size - 1).map { network + it }.filter { it != ip }.map(::intToIp)
    }

    companion object {
        private fun intToIp(v: Int) =
            "${(v ushr 24) and 0xFF}.${(v ushr 16) and 0xFF}.${(v ushr 8) and 0xFF}.${v and 0xFF}"

        fun current(): List<LocalNetwork> = NetworkInterface.getNetworkInterfaces().toList()
            .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
            .filterNot { it.name.startsWith("tun") || it.name.startsWith("rmnet") || it.name.startsWith("ccmni") }
            .flatMap { nif ->
                nif.interfaceAddresses.mapNotNull { ia ->
                    val a = ia.address as? Inet4Address ?: return@mapNotNull null
                    if (!a.isSiteLocalAddress) return@mapNotNull null
                    LocalNetwork(nif.name, a, ia.networkPrefixLength.toInt())
                }
            }
    }
}

/** ONVIF WS-Discovery: a SOAP Probe sent by UDP multicast to 239.255.255.250:3702. */
object WsDiscovery {
    val MULTICAST_TARGET = InetSocketAddress("239.255.255.250", 3702)

    fun probeMessage(withTypes: Boolean): String = """<?xml version="1.0" encoding="UTF-8"?>
<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
<e:Header><w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID><w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To><w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>
<e:Body><d:Probe>${if (withTypes) "<d:Types>dn:NetworkVideoTransmitter</d:Types>" else ""}</d:Probe></e:Body>
</e:Envelope>"""

    /**
     * Sends a few probes (UDP is lossy; some cameras only answer the untyped form) and
     * collects ProbeMatches for [listenMs]. [local] pins the Wi-Fi interface so a VPN
     * such as Tailscale doesn't swallow the multicast.
     */
    suspend fun probe(
        local: LocalNetwork?,
        listenMs: Long = 3000,
        target: InetSocketAddress = MULTICAST_TARGET,
    ): List<DiscoveredCamera> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, DiscoveredCamera>()
        val socket = if (local != null) MulticastSocket(InetSocketAddress(local.address, 0)) else MulticastSocket(0)
        socket.use { s ->
            if (local != null) runCatching { s.networkInterface = NetworkInterface.getByName(local.interfaceName) }
            s.timeToLive = 4
            for (withTypes in listOf(true, false, true)) {
                val bytes = probeMessage(withTypes).toByteArray(Charsets.UTF_8)
                runCatching { s.send(DatagramPacket(bytes, bytes.size, target)) }
            }
            val buf = ByteArray(65_535)
            val deadline = System.currentTimeMillis() + listenMs
            while (currentCoroutineContext().isActive) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                s.soTimeout = left.toInt().coerceAtLeast(1)
                val packet = DatagramPacket(buf, buf.size)
                try {
                    s.receive(packet)
                } catch (_: SocketTimeoutException) {
                    break
                }
                val xml = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                parseProbeMatches(xml, packet.address).forEach { cam ->
                    found[cam.host] = found[cam.host]?.mergedWith(cam) ?: cam
                }
            }
        }
        found.values.toList()
    }

    internal fun parseProbeMatches(xml: String, sender: InetAddress?): List<DiscoveredCamera> =
        Xml.elements(xml, "ProbeMatch").mapNotNull { m ->
            val xaddrs = Xml.text(m.content, "XAddrs").orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() }
            // Prefer an IPv4 XAddr; fall back to the UDP sender with the default port.
            val uri = xaddrs.mapNotNull { runCatching { URI(it) }.getOrNull() }
                .firstOrNull { it.host != null && !it.host.contains(':') && !it.host.startsWith("[") }
            val host = uri?.host ?: (sender as? Inet4Address)?.hostAddress ?: return@mapNotNull null
            val port = uri?.port?.takeIf { it > 0 } ?: 80
            val scopes = Xml.text(m.content, "Scopes").orEmpty().split(Regex("\\s+"))
            fun scope(kind: String) = scopes.firstOrNull { it.contains("onvif.org/$kind/", true) }
                ?.substringAfter("/$kind/")?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                ?.takeIf { it.isNotBlank() }
            DiscoveredCamera(
                host = host,
                port = port,
                name = scope("name"),
                hardware = scope("hardware"),
                viaWsDiscovery = true,
            )
        }
}

/**
 * Fallback for cameras that ignore WS-Discovery: TCP-connect every host in the subnet on
 * common ONVIF ports, then confirm with an unauthenticated GetSystemDateAndTime
 * (ONVIF allows it without credentials), so a router's web UI on :80 doesn't count.
 */
class SubnetScanner(baseHttp: OkHttpClient) {

    private val http = baseHttp.newBuilder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun scan(
        hosts: List<String>,
        ports: List<Int> = DEFAULT_PORTS,
        connectTimeoutMs: Int = 400,
        parallelism: Int = 64,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Flow<DiscoveredCamera> = channelFlow {
        val io = Dispatchers.IO.limitedParallelism(parallelism)
        val done = AtomicInteger()
        coroutineScope {
            hosts.forEach { host ->
                launch(io) {
                    for (port in ports) {
                        if (isOpen(host, port, connectTimeoutMs) && isOnvif(host, port)) {
                            send(DiscoveredCamera(host, port, viaPortScan = true))
                            break
                        }
                    }
                    onProgress(done.incrementAndGet(), hosts.size)
                }
            }
        }
    }

    private fun isOpen(host: String, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs); true }
    } catch (_: Exception) {
        false
    }

    fun isOnvif(host: String, port: Int): Boolean {
        val body = """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl"><s:Body><tds:GetSystemDateAndTime/></s:Body></s:Envelope>"""
        val req = Request.Builder()
            .url("http://$host:$port/onvif/device_service")
            .post(body.toRequestBody("application/soap+xml; charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                text.contains("Envelope") &&
                    (text.contains("GetSystemDateAndTimeResponse") || text.contains("Fault"))
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        val DEFAULT_PORTS = listOf(8899, 80, 8000, 8080)
    }
}
