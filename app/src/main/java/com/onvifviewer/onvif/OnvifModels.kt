package com.onvifviewer.onvif

data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    val firmwareVersion: String,
    val serialNumber: String,
)

data class MediaProfile(
    val token: String,
    val name: String,
    val width: Int?,
    val height: Int?,
    val encoding: String?,
    val hasPtzConfiguration: Boolean,
) {
    val label: String
        get() = buildString {
            append(name.ifBlank { token })
            if (width != null && height != null) append(" · ${width}×$height")
            if (!encoding.isNullOrBlank()) append(" · $encoding")
        }
}

data class StreamUri(
    val uri: String,
    val invalidAfterConnect: Boolean,
    val invalidAfterReboot: Boolean,
)

data class PtzNode(val token: String, val name: String?)

data class PtzStatus(
    val pan: Float?,
    val tilt: Float?,
    val zoom: Float?,
    val panTiltMoveStatus: String?,
    val zoomMoveStatus: String?,
) {
    val isMoving: Boolean
        get() = panTiltMoveStatus.equals("MOVING", true) || zoomMoveStatus.equals("MOVING", true)
}

/** Failures, split so the UI can tell "wrong IP/port" apart from "wrong credentials". */
sealed class OnvifException(message: String, cause: Throwable? = null) : Exception(message, cause) {

    /** Never got an HTTP response: wrong IP, wrong port, camera off, tailnet down. */
    class Unreachable(message: String, cause: Throwable? = null) : OnvifException(message, cause)

    /** The camera answered with a SOAP Fault that looks like an authentication failure. */
    class AuthFailed(val reason: String) : OnvifException("Authentication failed: $reason")

    /** The camera answered with some other SOAP Fault. */
    class SoapFault(val code: String?, val reason: String) :
        OnvifException("Camera rejected the request: $reason")

    /** HTTP error without a SOAP Fault body (e.g. 404 = no ONVIF service on this path/port). */
    class HttpError(val code: Int, message: String) : OnvifException(message)

    /** Got a response but couldn't find what we expected in it. */
    class Malformed(message: String) : OnvifException(message)
}
