package com.akramhub.music

import com.akramhub.music.auth.SubsonicToken
import com.akramhub.music.lyrics.LyricsException
import com.akramhub.music.lyrics.LyricsSaveRequestDto
import com.akramhub.music.lyrics.RetrofitLyricsClient
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class LyricsRecordingInterceptor(private val responder: (Request) -> Response) :
    Interceptor {
    val requests = mutableListOf<Request>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        requests += request
        return responder(request)
    }
}

class RetrofitLyricsClientTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val token = SubsonicToken(salt = "s123", token = "deadbeef")
    private val baseUrl = "https://music.tail77353b.ts.net"

    private fun jsonResponse(request: Request, code: Int = 200, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun createClient(interceptor: Interceptor): RetrofitLyricsClient = RetrofitLyricsClient(
        okHttpClient = OkHttpClient.Builder().addInterceptor(interceptor).build(),
        json = json
    )

    @Test
    fun getLyricsSendsSubsonicHeadersAndParsesPayload() = runTest {
        val payload = """
            {
              "song_id": "sg-1",
              "status": "synced",
              "lrc_path": "track.lrc",
              "content": "[00:01.00] سلام\n",
              "size_bytes": 20,
              "updated_at": "2026-12-18T09:00:00+00:00",
              "extra_ignored": true
            }
        """.trimIndent()
        val interceptor = LyricsRecordingInterceptor { req -> jsonResponse(req, body = payload) }
        val client = createClient(interceptor)

        val result = client.getLyrics(baseUrl, "AKRAM", token, "sg-1")

        assertTrue(result.isSuccess)
        val dto = result.getOrThrow()
        assertEquals("synced", dto.status)
        assertEquals("track.lrc", dto.lrcPath)
        assertEquals("[00:01.00] سلام\n", dto.content)

        val request = interceptor.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/lyrics/sg-1", request.url.encodedPath)
        assertEquals("AKRAM", request.header("X-Subsonic-User"))
        assertEquals("deadbeef", request.header("X-Subsonic-Token"))
        assertEquals("s123", request.header("X-Subsonic-Salt"))
    }

    @Test
    fun fetchLyricsParsesStructuredNotFoundAndConflictResponses() = runTest {
        val existsJson =
            """{"song_id":"existing-song","status":"exists","existing_status":"synced"}"""
        val interceptor = LyricsRecordingInterceptor { req ->
            when (req.url.encodedPath) {
                "/api/lyrics/missing-song/fetch" -> jsonResponse(
                    req,
                    code = 404,
                    body = """{"song_id":"missing-song","status":"not_found","message":"None"}"""
                )
                "/api/lyrics/existing-song/fetch" -> jsonResponse(
                    req,
                    code = 409,
                    body = existsJson
                )
                else -> error("Unexpected path: ${req.url.encodedPath}")
            }
        }
        val client = createClient(interceptor)

        val notFound = client.fetchLyrics(baseUrl, "AKRAM", token, "missing-song").getOrThrow()
        assertEquals("not_found", notFound.status)
        assertEquals("None", notFound.message)

        val exists = client.fetchLyrics(baseUrl, "AKRAM", token, "existing-song").getOrThrow()
        assertEquals("exists", exists.status)
        assertEquals("synced", exists.existingStatus)
        assertEquals("false", interceptor.requests.first().url.queryParameter("force"))
    }

    @Test
    fun mapsAuthTimeoutAndNetworkFailures() = runTest {
        val unauthorizedClient = createClient(
            LyricsRecordingInterceptor { req ->
                jsonResponse(req, code = 401, body = """{"detail":"Not authenticated"}""")
            }
        )
        assertTrue(
            unauthorizedClient.getLyrics(baseUrl, "AKRAM", token, "sg-1")
                .exceptionOrNull() is LyricsException.Unauthorized
        )
        assertTrue(
            unauthorizedClient.fetchLyrics(baseUrl, "AKRAM", token, "sg-1")
                .exceptionOrNull() is LyricsException.Unauthorized
        )

        val timeoutClient = createClient(
            LyricsRecordingInterceptor { throw SocketTimeoutException("timeout") }
        )
        assertTrue(
            timeoutClient.fetchLyrics(baseUrl, "AKRAM", token, "sg-1")
                .exceptionOrNull() is LyricsException.TimeoutError
        )

        val networkClient = createClient(
            LyricsRecordingInterceptor { throw IOException("unreachable") }
        )
        assertTrue(
            networkClient.getLyrics(baseUrl, "AKRAM", token, "sg-1")
                .exceptionOrNull() is LyricsException.NetworkError
        )
    }

    @Test
    fun surfacesServerDetailOnGenericHttp404And503() = runTest {
        val client = createClient(
            LyricsRecordingInterceptor { req ->
                if (req.method == "POST") {
                    jsonResponse(req, code = 404, body = """{"detail":"Song not found"}""")
                } else {
                    jsonResponse(req, code = 503, body = """{"detail":"LRCLIB unavailable"}""")
                }
            }
        )

        val postErr = client.fetchLyrics(baseUrl, "AKRAM", token, "bad")
            .exceptionOrNull() as LyricsException.HttpError
        assertEquals(404, postErr.statusCode)
        assertEquals("Song not found", postErr.message)

        val getErr = client.getLyrics(baseUrl, "AKRAM", token, "bad")
            .exceptionOrNull() as LyricsException.HttpError
        assertEquals(503, getErr.statusCode)
        assertEquals("LRCLIB unavailable", getErr.message)
    }

    @Test
    fun saveLyricsSendsPutBodyWithAllFieldsAndParsesResponse() = runTest {
        val responseBody = """
            {
              "song_id": "sg-1",
              "status": "synced",
              "saved": true,
              "overwritten": false,
              "existing_status": "missing",
              "lrc_path": "track.lrc",
              "size_bytes": 18,
              "updated_at": "2026-12-18T10:15:00+00:00",
              "saved_by": "AKRAM",
              "scan_triggered": true,
              "scanning": true,
              "scan_count": 20
            }
        """.trimIndent()
        val interceptor = LyricsRecordingInterceptor { req ->
            jsonResponse(req, body = responseBody)
        }
        val client = createClient(interceptor)
        val payload = LyricsSaveRequestDto(
            content = "[00:01.00]سلام\n",
            overwrite = true,
            allowDowngrade = false,
            fullScan = false
        )

        val dto = client.saveLyrics(baseUrl, "AKRAM", token, "sg-1", payload).getOrThrow()
        assertEquals("synced", dto.status)
        assertEquals("track.lrc", dto.lrcPath)
        assertEquals("2026-12-18T10:15:00+00:00", dto.updatedAt)
        assertTrue(dto.scanTriggered)

        val request = interceptor.requests.single()
        assertEquals("PUT", request.method)
        assertEquals("/api/lyrics/sg-1", request.url.encodedPath)
        assertEquals("AKRAM", request.header("X-Subsonic-User"))
        assertEquals("deadbeef", request.header("X-Subsonic-Token"))
        assertEquals("s123", request.header("X-Subsonic-Salt"))

        val buffer = Buffer()
        request.body?.writeTo(buffer)
        val sent = json.parseToJsonElement(buffer.readUtf8()).jsonObject
        assertEquals("[00:01.00]سلام\n", sent.getValue("content").jsonPrimitive.content)
        assertTrue(sent.getValue("overwrite").jsonPrimitive.boolean)
        assertFalse(sent.getValue("allow_downgrade").jsonPrimitive.boolean)
        assertFalse(sent.getValue("full_scan").jsonPrimitive.boolean)
    }

    @Test
    fun saveLyricsMapsErrorStatusCodesAndNetworkFailures() = runTest {
        val payload = LyricsSaveRequestDto(
            content = "plain\n",
            overwrite = true,
            allowDowngrade = false,
            fullScan = false
        )
        val cases = listOf(
            400 to "Lyrics content must not be empty",
            404 to "Song not found in Navidrome",
            409 to "set allow_downgrade=true to replace it.",
            413 to "Lyrics content exceeds maximum allowed size (262144 bytes)"
        )
        for ((code, detail) in cases) {
            val client = createClient(
                LyricsRecordingInterceptor { req ->
                    jsonResponse(req, code = code, body = """{"detail":"$detail"}""")
                }
            )
            val err = client.saveLyrics(baseUrl, "AKRAM", token, "sg-1", payload)
                .exceptionOrNull() as LyricsException.HttpError
            assertEquals(code, err.statusCode)
            assertEquals(detail, err.message)
        }

        val unauth = createClient(
            LyricsRecordingInterceptor { req ->
                jsonResponse(req, code = 401, body = """{"detail":"Not authenticated"}""")
            }
        )
        assertTrue(
            unauth.saveLyrics(baseUrl, "AKRAM", token, "sg-1", payload)
                .exceptionOrNull() is LyricsException.Unauthorized
        )

        val offline = createClient(LyricsRecordingInterceptor { throw IOException("down") })
        assertTrue(
            offline.saveLyrics(baseUrl, "AKRAM", token, "sg-1", payload)
                .exceptionOrNull() is LyricsException.NetworkError
        )
    }
}
