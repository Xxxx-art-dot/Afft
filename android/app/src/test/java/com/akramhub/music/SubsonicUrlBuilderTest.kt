package com.akramhub.music

import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import com.akramhub.music.subsonic.SubsonicUrlBuilder
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicUrlBuilderTest {
    @Test
    fun buildsAuthQueryParamsWithAndWithoutJsonFormat() {
        val token = SubsonicToken(salt = "s123", token = "t456")

        val jsonParams = SubsonicUrlBuilder.authQueryParams(
            username = "akram",
            token = token
        )
        assertEquals("akram", jsonParams["u"])
        assertEquals("t456", jsonParams["t"])
        assertEquals("s123", jsonParams["s"])
        assertEquals(SubsonicAuth.API_VERSION, jsonParams["v"])
        assertEquals(SubsonicAuth.CLIENT_NAME, jsonParams["c"])
        assertEquals("json", jsonParams["f"])

        val binaryParams = SubsonicUrlBuilder.authQueryParams(
            username = "akram",
            token = token,
            includeJsonFormat = false
        )
        assertNull(binaryParams["f"])
        assertEquals("akram", binaryParams["u"])
    }

    @Test
    fun buildsCoverArtUrlAndNormalizesTrailingSlash() {
        val token = SubsonicToken(salt = "abc123", token = "deadbeef")
        val url = SubsonicUrlBuilder.coverArtUrl(
            baseUrl = "https://music.tail77353b.ts.net/",
            username = "akram",
            token = token,
            coverArtId = "al-42",
            size = 300
        )

        val parsed = requireNotNull(url).toHttpUrl()
        assertEquals("https", parsed.scheme)
        assertEquals("music.tail77353b.ts.net", parsed.host)
        assertEquals(listOf("rest", "getCoverArt.view"), parsed.pathSegments)
        assertEquals("al-42", parsed.queryParameter("id"))
        assertEquals("300", parsed.queryParameter("size"))
        assertEquals("akram", parsed.queryParameter("u"))
        assertEquals("deadbeef", parsed.queryParameter("t"))
        assertEquals("abc123", parsed.queryParameter("s"))
        assertEquals(SubsonicAuth.API_VERSION, parsed.queryParameter("v"))
        assertEquals(SubsonicAuth.CLIENT_NAME, parsed.queryParameter("c"))
        assertNull(parsed.queryParameter("f"))
    }

    @Test
    fun omitsNonPositiveSizeAndReturnsNullForBlankIdOrInvalidUrl() {
        val token = SubsonicToken(salt = "s", token = "t")

        val noSize = SubsonicUrlBuilder.coverArtUrl(
            baseUrl = "https://music.tail77353b.ts.net",
            username = "akram",
            token = token,
            coverArtId = "sg-1",
            size = 0
        )
        assertNull(requireNotNull(noSize).toHttpUrl().queryParameter("size"))

        assertNull(
            SubsonicUrlBuilder.coverArtUrl(
                baseUrl = "https://music.tail77353b.ts.net",
                username = "akram",
                token = token,
                coverArtId = "   "
            )
        )
        assertNull(
            SubsonicUrlBuilder.coverArtUrl(
                baseUrl = "https://music.tail77353b.ts.net",
                username = "akram",
                token = token,
                coverArtId = null
            )
        )
        assertNull(
            SubsonicUrlBuilder.coverArtUrl(
                baseUrl = "not-a-valid-url",
                username = "akram",
                token = token,
                coverArtId = "al-1"
            )
        )
    }

    @Test
    fun buildsStreamUrlWithAuthAndOptionalTranscodeParams() {
        val token = SubsonicToken(salt = "salt99", token = "cafebabe")
        val url = SubsonicUrlBuilder.streamUrl(
            baseUrl = "https://music.tail77353b.ts.net/",
            username = "akram",
            token = token,
            songId = " sg-42 ",
            maxBitRate = 128,
            format = " opus "
        )

        val parsed = requireNotNull(url).toHttpUrl()
        assertEquals("https", parsed.scheme)
        assertEquals("music.tail77353b.ts.net", parsed.host)
        assertEquals(listOf("rest", "stream.view"), parsed.pathSegments)
        assertEquals("sg-42", parsed.queryParameter("id"))
        assertEquals("128", parsed.queryParameter("maxBitRate"))
        assertEquals("opus", parsed.queryParameter("format"))
        assertEquals("akram", parsed.queryParameter("u"))
        assertEquals("cafebabe", parsed.queryParameter("t"))
        assertEquals("salt99", parsed.queryParameter("s"))
        assertEquals(SubsonicAuth.API_VERSION, parsed.queryParameter("v"))
        assertEquals(SubsonicAuth.CLIENT_NAME, parsed.queryParameter("c"))
        assertNull(parsed.queryParameter("f"))
    }

    @Test
    fun omitsInvalidStreamOptionsAndReturnsNullForBlankIdOrInvalidUrl() {
        val token = SubsonicToken(salt = "s", token = "t")

        val minimal = SubsonicUrlBuilder.streamUrl(
            baseUrl = "https://music.tail77353b.ts.net",
            username = "akram",
            token = token,
            songId = "sg-1",
            maxBitRate = 0,
            format = "   "
        )
        val parsed = requireNotNull(minimal).toHttpUrl()
        assertNull(parsed.queryParameter("maxBitRate"))
        assertNull(parsed.queryParameter("format"))

        val negativeBitRate = SubsonicUrlBuilder.streamUrl(
            baseUrl = "https://music.tail77353b.ts.net",
            username = "akram",
            token = token,
            songId = "sg-1",
            maxBitRate = -64
        )
        assertNull(requireNotNull(negativeBitRate).toHttpUrl().queryParameter("maxBitRate"))

        assertNull(
            SubsonicUrlBuilder.streamUrl(
                baseUrl = "https://music.tail77353b.ts.net",
                username = "akram",
                token = token,
                songId = "   "
            )
        )
        assertNull(
            SubsonicUrlBuilder.streamUrl(
                baseUrl = "https://music.tail77353b.ts.net",
                username = "akram",
                token = token,
                songId = null
            )
        )
        assertNull(
            SubsonicUrlBuilder.streamUrl(
                baseUrl = "not-a-valid-url",
                username = "akram",
                token = token,
                songId = "sg-1"
            )
        )
    }
}
