package com.onvifviewer.onvif

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class WsSecurityTest {

    @Test
    fun digestMatchesIndependentlyComputedVector() {
        // Expected value computed outside Kotlin (PowerShell / .NET SHA1).
        val token = WsSecurity.createToken(
            password = "secret",
            nonce = ByteArray(16) { it.toByte() },
            created = "2026-12-17T16:09:00.000Z",
        )
        assertEquals("AAECAwQFBgcICQoLDA0ODw==", token.nonceB64)
        assertEquals("uYVSCcA9t5TAjy4XD4sI9TLk/aA=", token.digestB64)
    }

    @Test
    fun createdIsUtcIsoWithMillis() {
        assertEquals(
            "2026-12-17T16:09:00.000Z",
            WsSecurity.formatCreated(Instant.parse("2026-12-17T16:09:00Z")),
        )
    }

    @Test
    fun headerEscapesUsername() {
        val h = WsSecurity.securityHeader("a<b", WsSecurity.createToken("x"))
        assertTrue(h.contains("<wsse:Username>a&lt;b</wsse:Username>"))
        assertTrue(h.contains("#PasswordDigest"))
    }
}
