package com.akramhub.music

import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import com.akramhub.music.subsonic.AlbumListType
import com.akramhub.music.subsonic.RetrofitSubsonicClient
import com.akramhub.music.subsonic.SubsonicException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class RecordingInterceptor(private val responder: (Request) -> Response) : Interceptor {
    val requests = mutableListOf<Request>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        requests += request
        return responder(request)
    }
}

class RetrofitSubsonicClientTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val token = SubsonicToken(salt = "c19b2d", token = "26719a1196d2a940705a59634eb18eab")
    private val baseUrl = "https://music.tail77353b.ts.net"

    private fun jsonResponse(request: Request, code: Int = 200, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun createClient(interceptor: Interceptor): RetrofitSubsonicClient =
        RetrofitSubsonicClient(
            okHttpClient = OkHttpClient.Builder().addInterceptor(interceptor).build(),
            json = json
        )

    @Test
    fun parsesArtistsAndSendsAuthQueryParams() = runTest {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "openSubsonic": true,
                "artists": {
                  "ignoredArticles": "The El La",
                  "index": [
                    {
                      "name": "C",
                      "artist": [
                        {
                          "id": "ar-1",
                          "name": "Cheb Hasni",
                          "coverArt": "ar-1",
                          "albumCount": 3,
                          "musicBrainzId": "ignored-extra-field"
                        }
                      ]
                    },
                    {
                      "name": "D",
                      "artist": [
                        {
                          "id": "ar-2",
                          "name": "Dahmane El Harrachi",
                          "albumCount": 5
                        }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val interceptor = RecordingInterceptor { req -> jsonResponse(req, body = payload) }
        val client = createClient(interceptor)

        val result = client.getArtists(baseUrl, "akram", token)

        assertTrue(result.isSuccess)
        val artists = result.getOrThrow()
        assertEquals(2, artists.size)
        assertEquals("ar-1", artists[0].id)
        assertEquals("Cheb Hasni", artists[0].name)
        assertEquals("ar-1", artists[0].coverArtId)
        assertEquals(3, artists[0].albumCount)
        assertEquals("Dahmane El Harrachi", artists[1].name)

        val url = interceptor.requests.single().url
        assertEquals(listOf("rest", "getArtists.view"), url.pathSegments)
        assertEquals("akram", url.queryParameter("u"))
        assertEquals(token.token, url.queryParameter("t"))
        assertEquals(token.salt, url.queryParameter("s"))
        assertEquals(SubsonicAuth.API_VERSION, url.queryParameter("v"))
        assertEquals(SubsonicAuth.CLIENT_NAME, url.queryParameter("c"))
        assertEquals("json", url.queryParameter("f"))
    }

    @Test
    fun parsesArtistDetailWithAlbums() = runTest {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "artist": {
                  "id": "ar-1",
                  "name": "Cheb Hasni",
                  "coverArt": "ar-1",
                  "albumCount": 1,
                  "album": [
                    {
                      "id": "al-1",
                      "name": "El Visa",
                      "artist": "Cheb Hasni",
                      "artistId": "ar-1",
                      "coverArt": "al-1",
                      "songCount": 8,
                      "duration": 2100,
                      "year": 1993,
                      "genre": "Rai"
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val interceptor = RecordingInterceptor { req -> jsonResponse(req, body = payload) }
        val client = createClient(interceptor)

        val result = client.getArtist(baseUrl, "akram", token, "ar-1")

        assertTrue(result.isSuccess)
        val detail = result.getOrThrow()
        assertEquals("Cheb Hasni", detail.artist.name)
        assertEquals(1, detail.albums.size)
        assertEquals("al-1", detail.albums[0].id)
        assertEquals("El Visa", detail.albums[0].name)
        assertEquals(1993, detail.albums[0].year)
        assertEquals("ar-1", interceptor.requests.single().url.queryParameter("id"))
    }

    @Test
    fun parsesAlbumListWithTypeSizeAndOffset() = runTest {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "albumList2": {
                  "album": [
                    {
                      "id": "al-9",
                      "name": "Ya Rayah",
                      "artist": "Dahmane El Harrachi",
                      "songCount": 6,
                      "duration": 1800
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val interceptor = RecordingInterceptor { req -> jsonResponse(req, body = payload) }
        val client = createClient(interceptor)

        val result = client.getAlbumList(
            baseUrl = baseUrl,
            username = "akram",
            token = token,
            type = AlbumListType.ALPHABETICAL_BY_NAME,
            size = 30,
            offset = 10
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf("Ya Rayah"), result.getOrThrow().map { it.name })
        val url = interceptor.requests.single().url
        assertEquals(listOf("rest", "getAlbumList2.view"), url.pathSegments)
        assertEquals("alphabeticalByName", url.queryParameter("type"))
        assertEquals("30", url.queryParameter("size"))
        assertEquals("10", url.queryParameter("offset"))
    }

    @Test
    fun parsesAlbumDetailWithTracks() = runTest {
        val payload = """
            {
              "subsonic-response": {
                "status": "ok",
                "album": {
                  "id": "al-1",
                  "name": "El Visa",
                  "artist": "Cheb Hasni",
                  "artistId": "ar-1",
                  "coverArt": "al-1",
                  "songCount": 2,
                  "duration": 520,
                  "song": [
                    {
                      "id": "sg-1",
                      "title": "El Visa",
                      "album": "El Visa",
                      "albumId": "al-1",
                      "artist": "Cheb Hasni",
                      "artistId": "ar-1",
                      "coverArt": "sg-1",
                      "track": 1,
                      "discNumber": 1,
                      "duration": 265,
                      "bitRate": 320,
                      "suffix": "mp3",
                      "contentType": "audio/mpeg",
                      "size": 5242880
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val interceptor = RecordingInterceptor { req -> jsonResponse(req, body = payload) }
        val client = createClient(interceptor)

        val result = client.getAlbum(baseUrl, "akram", token, "al-1")

        assertTrue(result.isSuccess)
        val detail = result.getOrThrow()
        assertEquals("al-1", detail.album.id)
        assertEquals(1, detail.songs.size)
        val song = detail.songs[0]
        assertEquals("sg-1", song.id)
        assertEquals("El Visa", song.title)
        assertEquals(1, song.track)
        assertEquals(265, song.durationSeconds)
        assertEquals(320, song.bitRate)
        assertEquals("mp3", song.suffix)
        assertEquals(5242880L, song.sizeBytes)
        assertEquals("al-1", interceptor.requests.single().url.queryParameter("id"))
    }

    @Test
    fun parsesSearch3AndEmptyResultsCleanly() = runTest {
        val populatedPayload = """
            {
              "subsonic-response": {
                "status": "ok",
                "searchResult3": {
                  "artist": [{"id": "ar-1", "name": "Cheb Hasni"}],
                  "album": [{"id": "al-1", "name": "El Visa"}],
                  "song": [{"id": "sg-1", "title": "Matebkich"}]
                }
              }
            }
        """.trimIndent()
        val emptyPayload = """{"subsonic-response": {"status": "ok", "searchResult3": {}}}"""
        var callIndex = 0
        val interceptor = RecordingInterceptor { req ->
            val body = if (callIndex++ == 0) populatedPayload else emptyPayload
            jsonResponse(req, body = body)
        }
        val client = createClient(interceptor)

        val populated = client.search3(
            baseUrl = baseUrl,
            username = "akram",
            token = token,
            query = "hasni",
            artistCount = 5,
            albumCount = 10,
            songCount = 15,
            artistOffset = 1,
            albumOffset = 2,
            songOffset = 3
        )
        assertTrue(populated.isSuccess)
        val data = populated.getOrThrow()
        assertEquals(1, data.artists.size)
        assertEquals(1, data.albums.size)
        assertEquals("Matebkich", data.songs.single().title)

        val url = interceptor.requests.first().url
        assertEquals(listOf("rest", "search3.view"), url.pathSegments)
        assertEquals("hasni", url.queryParameter("query"))
        assertEquals("5", url.queryParameter("artistCount"))
        assertEquals("10", url.queryParameter("albumCount"))
        assertEquals("15", url.queryParameter("songCount"))
        assertEquals("1", url.queryParameter("artistOffset"))
        assertEquals("2", url.queryParameter("albumOffset"))
        assertEquals("3", url.queryParameter("songOffset"))

        val empty = client.search3(baseUrl, "akram", token, "nonexistent")
        assertTrue(empty.isSuccess)
        assertTrue(empty.getOrThrow().artists.isEmpty())
        assertTrue(empty.getOrThrow().albums.isEmpty())
        assertTrue(empty.getOrThrow().songs.isEmpty())
    }

    @Test
    fun mapsSubsonicEnvelopeFailureHttpErrorAndNetworkError() = runTest {
        val failedEnvelope = """
            {
              "subsonic-response": {
                "status": "failed",
                "error": {
                  "code": 70,
                  "message": "The requested data was not found."
                }
              }
            }
        """.trimIndent()
        val apiErrorClient = createClient(
            RecordingInterceptor { req -> jsonResponse(req, body = failedEnvelope) }
        )
        val apiResult = apiErrorClient.getAlbum(baseUrl, "akram", token, "missing")
        val apiErr = apiResult.exceptionOrNull() as SubsonicException.ApiError
        assertEquals(70, apiErr.code)
        assertEquals("The requested data was not found.", apiErr.message)

        val httpErrorClient = createClient(
            RecordingInterceptor { req -> jsonResponse(req, code = 401, body = "{}") }
        )
        val httpResult = httpErrorClient.getArtists(baseUrl, "akram", token)
        val httpErr = httpResult.exceptionOrNull() as SubsonicException.HttpError
        assertEquals(401, httpErr.statusCode)

        val networkErrorClient = createClient(
            Interceptor { throw IOException("timeout") }
        )
        val netResult = networkErrorClient.getAlbumList(baseUrl, "akram", token)
        assertTrue(netResult.exceptionOrNull() is SubsonicException.NetworkError)

        val missingBodyClient = createClient(
            RecordingInterceptor { req ->
                jsonResponse(req, body = """{"subsonic-response": {"status": "ok"}}""")
            }
        )
        val missingResult = missingBodyClient.getArtist(baseUrl, "akram", token, "ar-1")
        assertTrue(missingResult.exceptionOrNull() is SubsonicException.EmptyBodyError)

        val serverErrorClient = createClient(
            RecordingInterceptor { req -> jsonResponse(req, code = 500, body = "Internal Error") }
        )
        val serverErr = serverErrorClient.getArtists(baseUrl, "akram", token).exceptionOrNull()
        assertEquals(500, (serverErr as SubsonicException.HttpError).statusCode)

        val malformedJsonClient = createClient(
            RecordingInterceptor { req -> jsonResponse(req, body = "not-valid-json") }
        )
        val malformedErr = malformedJsonClient.getAlbum(baseUrl, "akram", token, "al-1")
        assertTrue(malformedErr.exceptionOrNull() is SubsonicException.EmptyBodyError)
    }
}
