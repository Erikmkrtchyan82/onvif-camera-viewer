package com.onvifviewer.onvif

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Talks to an ONVIF camera with hand-written SOAP 1.2 envelopes over OkHttp.
 * Service paths are the fixed ones this camera family uses (/onvif/device_service, ...).
 *
 * The [http] client's timeouts are the connection timeout: build it per camera.
 */
class OnvifClient(
    private val http: OkHttpClient,
    host: String,
    port: Int,
    private val username: String,
    private val password: String,
) {
    private val baseUrl = "http://${formatHost(host)}:$port/onvif"

    // ---------------------------------------------------------------- device

    suspend fun getDeviceInformation(): DeviceInfo {
        val xml = call(
            service = "device_service",
            namespaces = """xmlns:tds="$NS_DEVICE"""",
            body = "<tds:GetDeviceInformation/>",
        )
        if (!xml.contains("GetDeviceInformationResponse")) {
            throw OnvifException.Malformed("Unexpected response to GetDeviceInformation")
        }
        return DeviceInfo(
            manufacturer = Xml.text(xml, "Manufacturer").orEmpty(),
            model = Xml.text(xml, "Model").orEmpty(),
            firmwareVersion = Xml.text(xml, "FirmwareVersion").orEmpty(),
            serialNumber = Xml.text(xml, "SerialNumber").orEmpty(),
        )
    }

    // ----------------------------------------------------------------- media

    suspend fun getProfiles(): List<MediaProfile> {
        val xml = call(
            service = "media_service",
            namespaces = """xmlns:trt="$NS_MEDIA"""",
            body = "<trt:GetProfiles/>",
        )
        return parseProfiles(xml).ifEmpty {
            throw OnvifException.Malformed("Camera returned no media profiles")
        }
    }

    suspend fun getStreamUri(profileToken: String): StreamUri {
        val xml = call(
            service = "media_service",
            namespaces = """xmlns:trt="$NS_MEDIA" xmlns:tt="$NS_SCHEMA"""",
            body = """
                <trt:GetStreamUri>
                  <trt:StreamSetup>
                    <tt:Stream>RTP-Unicast</tt:Stream>
                    <tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport>
                  </trt:StreamSetup>
                  <trt:ProfileToken>${Xml.escape(profileToken)}</trt:ProfileToken>
                </trt:GetStreamUri>
            """.trimIndent(),
        )
        val uri = Xml.text(xml, "Uri")
            ?: throw OnvifException.Malformed("GetStreamUri response had no <Uri>")
        return StreamUri(
            uri = uri,
            invalidAfterConnect = Xml.text(xml, "InvalidAfterConnect").toBool(),
            invalidAfterReboot = Xml.text(xml, "InvalidAfterReboot").toBool(),
        )
    }

    // ------------------------------------------------------------------- PTZ

    /** Empty list = camera has no PTZ node (no motors). Throws if the PTZ service is missing. */
    suspend fun getPtzNodes(): List<PtzNode> {
        val xml = call(
            service = "ptz_service",
            namespaces = """xmlns:tptz="$NS_PTZ"""",
            body = "<tptz:GetNodes/>",
        )
        return Xml.elements(xml, "PTZNode").mapNotNull { el ->
            el.attributes["token"]?.let { PtzNode(it, Xml.text(el.content, "Name")) }
        }
    }

    /** pan/tilt in -1..1, zoom in -1..1 (sign = direction). Moves until [ptzStop] or the camera timeout. */
    suspend fun ptzContinuousMove(profileToken: String, pan: Float, tilt: Float, zoom: Float) {
        call(
            service = "ptz_service",
            namespaces = """xmlns:tptz="$NS_PTZ" xmlns:tt="$NS_SCHEMA"""",
            body = """
                <tptz:ContinuousMove>
                  <tptz:ProfileToken>${Xml.escape(profileToken)}</tptz:ProfileToken>
                  <tptz:Velocity>
                    <tt:PanTilt x="${fmt(pan)}" y="${fmt(tilt)}"/>
                    <tt:Zoom x="${fmt(zoom)}"/>
                  </tptz:Velocity>
                </tptz:ContinuousMove>
            """.trimIndent(),
        )
    }

    suspend fun ptzStop(profileToken: String) {
        call(
            service = "ptz_service",
            namespaces = """xmlns:tptz="$NS_PTZ"""",
            body = """
                <tptz:Stop>
                  <tptz:ProfileToken>${Xml.escape(profileToken)}</tptz:ProfileToken>
                  <tptz:PanTilt>true</tptz:PanTilt>
                  <tptz:Zoom>true</tptz:Zoom>
                </tptz:Stop>
            """.trimIndent(),
        )
    }

    suspend fun getPtzStatus(profileToken: String): PtzStatus {
        val xml = call(
            service = "ptz_service",
            namespaces = """xmlns:tptz="$NS_PTZ"""",
            body = "<tptz:GetStatus><tptz:ProfileToken>${Xml.escape(profileToken)}</tptz:ProfileToken></tptz:GetStatus>",
        )
        return parsePtzStatus(xml)
    }

    // ------------------------------------------------------------- transport

    private suspend fun call(service: String, namespaces: String, body: String): String {
        val token = WsSecurity.createToken(password)
        val envelope = """<?xml version="1.0" encoding="UTF-8"?>
            |<soap:Envelope xmlns:soap="$NS_SOAP" $namespaces>
            |<soap:Header>${WsSecurity.securityHeader(username, token)}</soap:Header>
            |<soap:Body>$body</soap:Body>
            |</soap:Envelope>""".trimMargin()

        val request = Request.Builder()
            .url("$baseUrl/$service")
            .post(envelope.toRequestBody(SOAP_MEDIA_TYPE))
            .build()

        // Whole exchange on IO: the body is streamed from the socket by string(), which
        // Android forbids on the main thread (callers use viewModelScope = Main).
        val (code, text) = withContext(Dispatchers.IO) {
            try {
                http.newCall(request).await().use { it.code to (it.body?.string().orEmpty()) }
            } catch (e: IOException) {
                throw mapNetworkError(e)
            }
        }

        if (text.contains(":Fault") || text.contains("<Fault")) throw parseFault(text, code)
        if (code == 401) throw OnvifException.AuthFailed("HTTP 401 Unauthorized")
        if (code !in 200..299) {
            val hint = if (code == 404) " — no ONVIF $service at this port?" else ""
            throw OnvifException.HttpError(code, "HTTP $code from camera$hint")
        }
        return text
    }

    private fun mapNetworkError(e: IOException): OnvifException = when (e) {
        is UnknownHostException -> OnvifException.Unreachable("Unknown host — check the IP address", e)
        is ConnectException -> OnvifException.Unreachable(
            "Connection refused — wrong IP/port, or camera is off", e,
        )
        is NoRouteToHostException -> OnvifException.Unreachable(
            "No route to camera — not on its network, or Tailscale is down", e,
        )
        is InterruptedIOException -> OnvifException.Unreachable(
            "Timed out — camera unreachable (wrong IP, camera off, or slow/remote link)", e,
        )
        else -> OnvifException.Unreachable("Network error: ${e.message ?: e.javaClass.simpleName}", e)
    }

    companion object {
        const val NS_SOAP = "http://www.w3.org/2003/05/soap-envelope"
        const val NS_DEVICE = "http://www.onvif.org/ver10/device/wsdl"
        const val NS_MEDIA = "http://www.onvif.org/ver10/media/wsdl"
        const val NS_PTZ = "http://www.onvif.org/ver20/ptz/wsdl"
        const val NS_SCHEMA = "http://www.onvif.org/ver10/schema"

        private val SOAP_MEDIA_TYPE = "application/soap+xml; charset=utf-8".toMediaType()

        private fun formatHost(host: String): String {
            val h = host.trim()
            return if (h.contains(':') && !h.startsWith("[")) "[$h]" else h
        }

        private fun fmt(v: Float) = String.format(Locale.US, "%.3f", v.coerceIn(-1f, 1f))

        private fun String?.toBool() = this?.trim().equals("true", ignoreCase = true)

        internal fun parseProfiles(xml: String): List<MediaProfile> =
            Xml.elements(xml, "Profiles").mapNotNull { el ->
                val token = el.attributes["token"] ?: return@mapNotNull null
                MediaProfile(
                    token = token,
                    name = Xml.text(el.content, "Name").orEmpty(),
                    width = Xml.text(el.content, "Width")?.toIntOrNull(),
                    height = Xml.text(el.content, "Height")?.toIntOrNull(),
                    encoding = Xml.text(el.content, "Encoding"),
                    hasPtzConfiguration = Xml.elements(el.content, "PTZConfiguration").isNotEmpty(),
                )
            }

        internal fun parsePtzStatus(xml: String): PtzStatus {
            val position = Xml.elements(xml, "Position").firstOrNull()?.content.orEmpty()
            val panTilt = Xml.elements(position, "PanTilt").firstOrNull()?.attributes
            val zoom = Xml.elements(position, "Zoom").firstOrNull()?.attributes
            val moveStatus = Xml.elements(xml, "MoveStatus").firstOrNull()?.content.orEmpty()
            return PtzStatus(
                pan = panTilt?.get("x")?.toFloatOrNull(),
                tilt = panTilt?.get("y")?.toFloatOrNull(),
                zoom = zoom?.get("x")?.toFloatOrNull(),
                panTiltMoveStatus = Xml.text(moveStatus, "PanTilt"),
                zoomMoveStatus = Xml.text(moveStatus, "Zoom"),
            )
        }

        internal fun parseFault(xml: String, httpCode: Int): OnvifException {
            val reason = Xml.text(xml, "Text") ?: Xml.text(xml, "faultstring") ?: "SOAP Fault"
            // Subcode values look like "ter:NotAuthorized"; take every <Value> in the Fault.
            val codes = Xml.elements(xml, "Value").map { it.content.trim() }
            val looksLikeAuth = httpCode == 401 ||
                codes.any { it.contains("NotAuthorized", true) || it.contains("FailedAuthentication", true) } ||
                listOf("auth", "password", "username", "credential").any { reason.contains(it, true) }
            return if (looksLikeAuth) OnvifException.AuthFailed(reason)
            else OnvifException.SoapFault(codes.lastOrNull(), reason)
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) =
            cont.resume(response) { _ -> response.close() }
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
