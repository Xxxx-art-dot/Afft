package com.akramhub.music.subsonic

import com.akramhub.music.auth.SubsonicToken
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import retrofit2.http.QueryMap

private interface SubsonicRestService {
    @GET("rest/getArtists.view")
    suspend fun getArtists(@QueryMap auth: Map<String, String>): SubsonicEnvelope

    @GET("rest/getArtist.view")
    suspend fun getArtist(
        @Query("id") artistId: String,
        @QueryMap auth: Map<String, String>
    ): SubsonicEnvelope

    @GET("rest/getAlbumList2.view")
    suspend fun getAlbumList2(
        @Query("type") type: String,
        @Query("size") size: Int,
        @Query("offset") offset: Int,
        @QueryMap auth: Map<String, String>
    ): SubsonicEnvelope

    @GET("rest/getAlbum.view")
    suspend fun getAlbum(
        @Query("id") albumId: String,
        @QueryMap auth: Map<String, String>
    ): SubsonicEnvelope

    @GET("rest/search3.view")
    suspend fun search3(
        @Query("query") query: String,
        @Query("artistCount") artistCount: Int,
        @Query("albumCount") albumCount: Int,
        @Query("songCount") songCount: Int,
        @Query("artistOffset") artistOffset: Int,
        @Query("albumOffset") albumOffset: Int,
        @Query("songOffset") songOffset: Int,
        @QueryMap auth: Map<String, String>
    ): SubsonicEnvelope
}

@Singleton
class RetrofitSubsonicClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) : SubsonicClient {
    private var cachedUrl: String? = null
    private var cachedService: SubsonicRestService? = null

    override suspend fun getArtists(
        baseUrl: String,
        username: String,
        token: SubsonicToken
    ): Result<List<SubsonicArtist>> = executeSubsonic(baseUrl, username, token) { service, auth ->
        val body = service.getArtists(auth)
        val response = unwrapOrThrow(body)
        response.artists?.index.orEmpty()
            .flatMap { index -> index.artist.orEmpty() }
            .map { it.toDomain() }
    }

    override suspend fun getArtist(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        artistId: String
    ): Result<SubsonicArtistDetail> = executeSubsonic(baseUrl, username, token) { service, auth ->
        val body = service.getArtist(artistId = artistId, auth = auth)
        val response = unwrapOrThrow(body)
        val artist = response.artist
            ?: throw SubsonicException.EmptyBodyError("Missing artist details in server response")
        artist.toDomain()
    }

    override suspend fun getAlbumList(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        type: AlbumListType,
        size: Int,
        offset: Int
    ): Result<List<SubsonicAlbum>> = executeSubsonic(baseUrl, username, token) { service, auth ->
        val body = service.getAlbumList2(
            type = type.apiValue,
            size = size,
            offset = offset,
            auth = auth
        )
        val response = unwrapOrThrow(body)
        response.albumList2?.album.orEmpty().map { it.toDomain() }
    }

    override suspend fun getAlbum(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        albumId: String
    ): Result<SubsonicAlbumDetail> = executeSubsonic(baseUrl, username, token) { service, auth ->
        val body = service.getAlbum(albumId = albumId, auth = auth)
        val response = unwrapOrThrow(body)
        val album = response.album
            ?: throw SubsonicException.EmptyBodyError("Missing album details in server response")
        album.toDomain()
    }

    override suspend fun search3(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        query: String,
        artistCount: Int,
        albumCount: Int,
        songCount: Int,
        artistOffset: Int,
        albumOffset: Int,
        songOffset: Int
    ): Result<SubsonicSearchResult> = executeSubsonic(baseUrl, username, token) { service, auth ->
        val body = service.search3(
            query = query,
            artistCount = artistCount,
            albumCount = albumCount,
            songCount = songCount,
            artistOffset = artistOffset,
            albumOffset = albumOffset,
            songOffset = songOffset,
            auth = auth
        )
        val response = unwrapOrThrow(body)
        response.searchResult3?.toDomain() ?: SubsonicSearchResult()
    }

    private suspend fun <T> executeSubsonic(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        call: suspend (SubsonicRestService, Map<String, String>) -> T
    ): Result<T> = try {
        val service = getOrCreateService(baseUrl)
        val auth = SubsonicUrlBuilder.authQueryParams(username = username, token = token)
        Result.success(call(service, auth))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(mapFailure(e))
    }

    private fun unwrapOrThrow(envelope: SubsonicEnvelope): SubsonicResponseBody {
        val response = envelope.subsonicResponse
        if (response.status != "ok") {
            val detail = response.error?.message?.takeIf { it.isNotBlank() }
                ?: "Subsonic request failed (status=${response.status})"
            throw SubsonicException.ApiError(code = response.error?.code, detail = detail)
        }
        return response
    }

    private fun getOrCreateService(baseUrl: String): SubsonicRestService = synchronized(this) {
        val normalized = baseUrl.trim().trimEnd('/') + "/"
        val existing = cachedService
        if (existing != null && cachedUrl == normalized) {
            return@synchronized existing
        }
        val created = Retrofit.Builder()
            .baseUrl(normalized)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SubsonicRestService::class.java)
        cachedUrl = normalized
        cachedService = created
        created
    }

    private fun mapFailure(throwable: Throwable): SubsonicException = when (throwable) {
        is SubsonicException -> throwable
        is HttpException -> {
            val message = when (throwable.code()) {
                401, 403 -> "Invalid username or password (HTTP ${throwable.code()})"
                else -> "Server request failed (HTTP ${throwable.code()})"
            }
            SubsonicException.HttpError(statusCode = throwable.code(), detail = message)
        }
        is IOException -> SubsonicException.NetworkError(
            detail = "Cannot reach server over Tailscale. Check Tailscale VPN.",
            cause = throwable
        )
        is SerializationException -> SubsonicException.EmptyBodyError(
            detail = "Invalid response from Subsonic server"
        )
        else -> SubsonicException.ApiError(
            code = null,
            detail = throwable.message ?: "Unexpected Subsonic client error"
        )
    }
}
