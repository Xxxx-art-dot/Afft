package com.akramhub.music

import com.akramhub.music.auth.ServerUrlValidator
import com.akramhub.music.auth.UrlValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlValidatorTest {
    @Test
    fun acceptsAndNormalizesValidHttpsTailnetUrl() {
        val result = ServerUrlValidator.validate("  https://Music.Tail77353b.TS.NET/  ")
        assertEquals(UrlValidationResult.Valid("https://music.tail77353b.ts.net"), result)
    }

    @Test
    fun acceptsExplicitNonDefaultPort() {
        val result = ServerUrlValidator.validate("https://music.tail77353b.ts.net:8443")
        assertEquals(UrlValidationResult.Valid("https://music.tail77353b.ts.net:8443"), result)
    }

    @Test
    fun rejectsBlankAndNonHttpsSchemes() {
        assertTrue(ServerUrlValidator.validate("   ") is UrlValidationResult.Invalid)
        assertTrue(
            ServerUrlValidator.validate("http://music.tail77353b.ts.net")
                is UrlValidationResult.Invalid,
        )
        assertTrue(
            ServerUrlValidator.validate("music.tail77353b.ts.net")
                is UrlValidationResult.Invalid,
        )
    }

    @Test
    fun rejectsNonTailnetHostsAndSubpaths() {
        assertTrue(
            ServerUrlValidator.validate("https://example.com")
                is UrlValidationResult.Invalid,
        )
        assertTrue(
            ServerUrlValidator.validate("https://.ts.net")
                is UrlValidationResult.Invalid,
        )
        assertTrue(
            ServerUrlValidator.validate("https://music.tail77353b.ts.net/api")
                is UrlValidationResult.Invalid,
        )
        assertTrue(
            ServerUrlValidator.validate("https://user:pass@music.tail77353b.ts.net")
                is UrlValidationResult.Invalid,
        )
    }
}
