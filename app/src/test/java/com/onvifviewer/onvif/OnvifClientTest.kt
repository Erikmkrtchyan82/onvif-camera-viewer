package com.onvifviewer.onvif

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

class OnvifClientTest {

    private lateinit var server: MockWebServer
    private val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun client() = OnvifClient(http, server.hostName, server.port, "admin", "pw")

    private fun soap(body: String) = MockResponse()
        .setHeader("Content-Type", "application/soap+xml; charset=utf-8")
        .setBody(
            """<?xml version="1.0" encoding="UTF-8"?>
            <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope"
              xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:trt="http://www.onvif.org/ver10/media/wsdl"
              xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">
            <SOAP-ENV:Body>$body</SOAP-ENV:Body></SOAP-ENV:Envelope>""",
        )

    @Test
    fun deviceInformationParsedAndRequestIsWellFormed() = runTest {
        server.enqueue(soap("""
            <tds:GetDeviceInformationResponse>
              <tds:Manufacturer>H264DVR</tds:Manufacturer>
              <tds:Model>XM530V200_X2-WQ-BL_8M</tds:Model>
              <tds:FirmwareVersion>V5.00.R02</tds:FirmwareVersion>
              <tds:SerialNumber>abc123</tds:SerialNumber>
              <tds:HardwareId>00001</tds:HardwareId>
            </tds:GetDeviceInformationResponse>"""))

        val info = client().getDeviceInformation()
        assertEquals("H264DVR", info.manufacturer)
        assertEquals("XM530V200_X2-WQ-BL_8M", info.model)
        assertEquals("abc123", info.serialNumber)

        val req = server.takeRequest()
        assertEquals("/onvif/device_service", req.path)
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/soap+xml"))
        val body = req.body.readUtf8()
        assertTrue(body.contains("<tds:GetDeviceInformation/>"))
        assertTrue(body.contains("<wsse:Username>admin</wsse:Username>"))
        assertFalse("plaintext password must not be sent", body.contains(">pw<"))
    }

    @Test
    fun profilesAndStreamUri() = runTest {
        server.enqueue(soap("""
            <trt:GetProfilesResponse>
              <trt:Profiles token="000" fixed="true">
                <tt:Name>mainStream</tt:Name>
                <tt:VideoSourceConfiguration token="000"><tt:Name>VideoS</tt:Name></tt:VideoSourceConfiguration>
                <tt:VideoEncoderConfiguration token="000"><tt:Name>VE</tt:Name><tt:Encoding>H264</tt:Encoding>
                  <tt:Resolution><tt:Width>3840</tt:Width><tt:Height>2160</tt:Height></tt:Resolution>
                </tt:VideoEncoderConfiguration>
                <tt:PTZConfiguration token="PTZConfigurationToken"><tt:Name>PTZ</tt:Name></tt:PTZConfiguration>
              </trt:Profiles>
              <trt:Profiles token="001" fixed="true">
                <tt:Name>subStream</tt:Name>
              </trt:Profiles>
            </trt:GetProfilesResponse>"""))
        server.enqueue(soap("""
            <trt:GetStreamUriResponse><trt:MediaUri>
              <tt:Uri>rtsp://192.168.27.8:554/user=rmsc_password=Xy7pQrSt_channel=0_stream=0&amp;onvif=0.sdp?real_stream</tt:Uri>
              <tt:InvalidAfterConnect>false</tt:InvalidAfterConnect>
              <tt:InvalidAfterReboot>false</tt:InvalidAfterReboot>
              <tt:Timeout>PT0S</tt:Timeout>
            </trt:MediaUri></trt:GetStreamUriResponse>"""))

        val profiles = client().getProfiles()
        assertEquals(listOf("000", "001"), profiles.map { it.token })
        assertEquals("mainStream", profiles[0].name)
        assertEquals(3840, profiles[0].width)
        assertEquals("H264", profiles[0].encoding)
        assertTrue(profiles[0].hasPtzConfiguration)
        assertFalse(profiles[1].hasPtzConfiguration)

        val uri = client().getStreamUri("000")
        assertEquals(
            "rtsp://192.168.27.8:554/user=rmsc_password=Xy7pQrSt_channel=0_stream=0&onvif=0.sdp?real_stream",
            uri.uri,
        )
        server.takeRequest()
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("<trt:ProfileToken>000</trt:ProfileToken>"))
        assertTrue(body.contains("<tt:Protocol>RTSP</tt:Protocol>"))
    }

    @Test
    fun soapFaultWithNotAuthorizedIsAuthFailure() = runTest {
        server.enqueue(soap("""
            <SOAP-ENV:Fault>
              <SOAP-ENV:Code><SOAP-ENV:Value>SOAP-ENV:Sender</SOAP-ENV:Value>
                <SOAP-ENV:Subcode><SOAP-ENV:Value>ter:NotAuthorized</SOAP-ENV:Value></SOAP-ENV:Subcode>
              </SOAP-ENV:Code>
              <SOAP-ENV:Reason><SOAP-ENV:Text xml:lang="en">Sender not Authorized</SOAP-ENV:Text></SOAP-ENV:Reason>
            </SOAP-ENV:Fault>""").setResponseCode(400))
        try {
            client().getDeviceInformation()
            fail("expected AuthFailed")
        } catch (e: OnvifException.AuthFailed) {
            assertEquals("Sender not Authorized", e.reason)
        }
    }

    @Test
    fun connectionRefusedIsUnreachable() = runTest {
        val freePort = ServerSocket(0).use { it.localPort }
        try {
            OnvifClient(http, "127.0.0.1", freePort, "admin", "pw").getDeviceInformation()
            fail("expected Unreachable")
        } catch (e: OnvifException.Unreachable) {
            assertTrue(e.message!!.contains("refused"))
        }
    }

    @Test
    fun http404WithoutFaultIsHttpError() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))
        try {
            client().getPtzNodes()
            fail("expected HttpError")
        } catch (e: OnvifException.HttpError) {
            assertEquals(404, e.code)
        }
    }

    @Test
    fun ptzNodesMoveAndStatus() = runTest {
        server.enqueue(soap("""
            <tptz:GetNodesResponse>
              <tptz:PTZNode token="NODE_000" FixedHomePosition="false"><tt:Name>PTZNode</tt:Name></tptz:PTZNode>
            </tptz:GetNodesResponse>"""))
        server.enqueue(soap("<tptz:ContinuousMoveResponse/>"))
        server.enqueue(soap("""
            <tptz:GetStatusResponse><tptz:PTZStatus>
              <tt:Position>
                <tt:PanTilt x="0.25" y="-0.5" space="http://www.onvif.org/ver10/tptz/PanTiltSpaces/PositionGenericSpace"/>
                <tt:Zoom x="0" space="http://www.onvif.org/ver10/tptz/ZoomSpaces/PositionGenericSpace"/>
              </tt:Position>
              <tt:MoveStatus><tt:PanTilt>IDLE</tt:PanTilt><tt:Zoom>IDLE</tt:Zoom></tt:MoveStatus>
              <tt:UtcTime>2026-12-17T16:09:00Z</tt:UtcTime>
            </tptz:PTZStatus></tptz:GetStatusResponse>"""))

        val c = client()
        assertEquals(listOf(PtzNode("NODE_000", "PTZNode")), c.getPtzNodes())
        c.ptzContinuousMove("000", 0.5f, -1.5f, 0f)
        val st = c.getPtzStatus("000")
        assertEquals(0.25f, st.pan)
        assertEquals(-0.5f, st.tilt)
        assertEquals(0f, st.zoom)
        assertFalse(st.isMoving)

        server.takeRequest()
        val move = server.takeRequest()
        assertEquals("/onvif/ptz_service", move.path)
        // Locale-independent decimals, velocity clamped to -1..1.
        assertTrue(move.body.readUtf8().contains("""<tt:PanTilt x="0.500" y="-1.000"/>"""))
    }
}
