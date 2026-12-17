package com.onvifviewer.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * A saved camera. The password is NOT stored here: it lives in [SecretStore]
 * (Keystore-backed encrypted prefs) under [passwordAlias].
 */
data class Camera(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = DEFAULT_ONVIF_PORT,
    val username: String,
    val passwordAlias: String,
    /** Force RTSP-over-TCP (interleaved). Often steadier over mobile data / Tailscale. */
    val rtspOverTcp: Boolean = false,
    /** Connect/read timeout for ONVIF calls and for the stream to start playing. */
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
) {
    val displayName: String get() = name.ifBlank { host }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("host", host)
        .put("port", port)
        .put("username", username)
        .put("passwordAlias", passwordAlias)
        .put("rtspOverTcp", rtspOverTcp)
        .put("timeoutSeconds", timeoutSeconds)

    companion object {
        const val DEFAULT_ONVIF_PORT = 8899
        const val DEFAULT_TIMEOUT_SECONDS = 10

        fun fromJson(o: JSONObject) = Camera(
            id = o.getString("id"),
            name = o.optString("name"),
            host = o.getString("host"),
            port = o.optInt("port", DEFAULT_ONVIF_PORT),
            username = o.optString("username"),
            passwordAlias = o.getString("passwordAlias"),
            rtspOverTcp = o.optBoolean("rtspOverTcp", false),
            timeoutSeconds = o.optInt("timeoutSeconds", DEFAULT_TIMEOUT_SECONDS),
        )

        fun listToJson(cameras: List<Camera>): String =
            JSONArray().apply { cameras.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(json: String?): List<Camera> {
            if (json.isNullOrBlank()) return emptyList()
            val arr = JSONArray(json)
            return (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }
    }
}
