package com.onvifviewer.onvif

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * WS-Security UsernameToken with PasswordDigest:
 *   digest = Base64(SHA1(nonce_bytes + created_utf8 + password_utf8))
 */
object WsSecurity {

    data class Token(val nonceB64: String, val created: String, val digestB64: String)

    private val random = SecureRandom()
    private val createdFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun randomNonce(): ByteArray = ByteArray(16).also(random::nextBytes)

    fun formatCreated(instant: Instant): String = createdFormat.format(instant)

    fun createToken(
        password: String,
        nonce: ByteArray = randomNonce(),
        created: String = formatCreated(Instant.now()),
    ): Token {
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(nonce)
        sha1.update(created.toByteArray(Charsets.UTF_8))
        sha1.update(password.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        return Token(b64.encodeToString(nonce), created, b64.encodeToString(sha1.digest()))
    }

    fun securityHeader(username: String, token: Token): String = """
        <wsse:Security soap:mustUnderstand="1" xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd" xmlns:wsu="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">
          <wsse:UsernameToken>
            <wsse:Username>${Xml.escape(username)}</wsse:Username>
            <wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-username-token-profile-1.0#PasswordDigest">${token.digestB64}</wsse:Password>
            <wsse:Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-wsse-wssecurity-soap-message-security-1.0#Base64Binary">${token.nonceB64}</wsse:Nonce>
            <wsu:Created>${token.created}</wsu:Created>
          </wsse:UsernameToken>
        </wsse:Security>
    """.trimIndent()
}
