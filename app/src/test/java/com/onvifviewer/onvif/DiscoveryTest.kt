package com.onvifviewer.onvif

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread

class DiscoveryTest {

    private val probeMatch = """<?xml version="1.0" encoding="UTF-8"?>
        <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope"
          xmlns:wsdd="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing">
        <SOAP-ENV:Body><wsdd:ProbeMatches><wsdd:ProbeMatch>
          <wsa:EndpointReference><wsa:Address>urn:uuid:1419d68a-1dd2-11b2-a105-000000000000</wsa:Address></wsa:EndpointReference>
          <wsdd:Types>dn:NetworkVideoTransmitter</wsdd:Types>
          <wsdd:Scopes>onvif://www.onvif.org/type/video_encoder onvif://www.onvif.org/name/IPC%20Garden onvif://www.onvif.org/hardware/XM530V200_X2-WQ-BL</wsdd:Scopes>
          <wsdd:XAddrs>http://[fe80::1]:8899/onvif/device_service http://192.168.27.8:8899/onvif/device_service</wsdd:XAddrs>
          <wsdd:MetadataVersion>1</wsdd:MetadataVersion>
        </wsdd:ProbeMatch></wsdd:ProbeMatches></SOAP-ENV:Body></SOAP-ENV:Envelope>"""

    @Test
    fun parsesProbeMatchPreferringIpv4XAddr() {
        val found = WsDiscovery.parseProbeMatches(probeMatch, null)
        assertEquals(1, found.size)
        val c = found[0]
        assertEquals("192.168.27.8", c.host)
        assertEquals(8899, c.port)
        assertEquals("IPC Garden", c.name)
        assertEquals("XM530V200_X2-WQ-BL", c.hardware)
        assertTrue(c.viaWsDiscovery)
    }

    @Test
    fun probeMessageIsWellFormedSoap() {
        val m = WsDiscovery.probeMessage(withTypes = true)
        assertTrue(m.contains("http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe"))
        assertTrue(m.contains("<d:Types>dn:NetworkVideoTransmitter</d:Types>"))
        assertFalse(WsDiscovery.probeMessage(withTypes = false).contains("<d:Types>"))
    }

    @Test
    fun probeRoundTripAgainstLocalResponder() = runBlocking {
        // A fake camera answering on localhost UDP (unicast stands in for multicast).
        val responder = DatagramSocket(0, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            val buf = ByteArray(8192)
            val p = DatagramPacket(buf, buf.size)
            responder.receive(p)
            val reply = probeMatch.toByteArray()
            responder.send(DatagramPacket(reply, reply.size, p.socketAddress))
        }
        val found = WsDiscovery.probe(
            local = null,
            listenMs = 1500,
            target = InetSocketAddress(InetAddress.getLoopbackAddress(), responder.localPort),
        )
        responder.close()
        assertEquals(listOf("192.168.27.8"), found.map { it.host })
    }

    @Test
    fun subnetHostsForSlash24() {
        val net = LocalNetwork("wlan0", InetAddress.getByName("192.168.27.11") as Inet4Address, 24)
        val hosts = net.scanHosts()
        assertEquals("192.168.27.0/24", net.cidr)
        assertEquals(253, hosts.size) // .1-.254 minus this phone
        assertEquals("192.168.27.1", hosts.first())
        assertEquals("192.168.27.254", hosts.last())
        assertFalse("192.168.27.11" in hosts)
    }

    @Test
    fun widePrefixIsCappedToOwnSlash24() {
        val net = LocalNetwork("wlan0", InetAddress.getByName("10.1.2.3") as Inet4Address, 16)
        assertEquals("10.1.2.0/24", net.cidr)
        assertEquals(253, net.scanHosts().size)
    }

    @Test
    fun subnetScanConfirmsOnvifAndIgnoresPlainWebServers() = runBlocking {
        val camera = MockWebServer().apply {
            enqueue(
                MockResponse().setBody(
                    """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body>
                       <tds:GetSystemDateAndTimeResponse xmlns:tds="http://www.onvif.org/ver10/device/wsdl"/>
                       </s:Body></s:Envelope>""",
                ),
            )
            start()
        }
        val router = MockWebServer().apply {
            enqueue(MockResponse().setBody("<html>Router login</html>"))
            start()
        }
        val scanner = SubnetScanner(OkHttpClient())
        val found = scanner.scan(
            hosts = listOf("127.0.0.1"),
            ports = listOf(router.port, camera.port),
        ).toList()
        camera.shutdown()
        router.shutdown()

        assertEquals(1, found.size)
        assertEquals(camera.port, found[0].port)
        assertTrue(found[0].viaPortScan)
        assertEquals("/onvif/device_service", camera.takeRequest().path)
    }

    @Test
    fun mergeKeepsDiscoveryPortAndCombinesSources() {
        val scan = DiscoveredCamera("192.168.27.8", 80, viaPortScan = true)
        val ws = DiscoveredCamera("192.168.27.8", 8899, name = "IPC", viaWsDiscovery = true)
        val merged = scan.mergedWith(ws)
        assertEquals(8899, merged.port)
        assertEquals("IPC", merged.name)
        assertTrue(merged.viaPortScan && merged.viaWsDiscovery)
    }
}
