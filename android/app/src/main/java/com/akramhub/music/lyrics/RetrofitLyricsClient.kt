package com.akramhub.music.lyrics

import com.akramhub.music.auth.SubsonicToken
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

private const val FETCH_READ_TIMEOUT_SECONDS = 30L
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val HTTP_CONFLICT = 409

private interface CompanionLyricsService {
    @GET("api/lyrics/{songId}")
    suspend fun getLyrics(
        @Path("songId") songId: String,
        @Header("X-Subsonic-User") username: String,
        @Header("X-Subsonic-Token") token: String,
        @Header("X-Subsonic-Salt") salt: String
    ): LyricsReadDto

    @POST("api/lyrics/{songId}/fetch")
    suspend fun fetchLyrics(
        @Path("songId") songId: String,
        @Query("force") force: Boolean,
        @Header("X-Subsonic-User") username: String,
        @Header("X-Subsonic-Token") token: String,
        @Header("X-Subsonic-Salt") salt: String
    ): Response<LyricsFetchDto>
}

@Singleton
class RetrofitLyricsClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) : LyricsClient {
    private val lyricsHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .readTimeout(FETCH_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
    private var cachedUrl: String? = null
    private var cachedService: CompanionLyricsService? = null

    override suspend fun getLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String
    ): Result<LyricsReadDto> = execute(baseUrl) { service ->
        service.getLyrics(
            songId = songId,
            username = username,
            token = token.token,
            salt = token.salt
        )
    }

    override suspend fun fetchLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String,
        force: Boolean
    ): Result<LyricsFetchDto> = execute(baseUrl) { service ->
        val response = service.fetchLyrics(
            songId = songId,
            force = force,
            username = username,
            token = token.token,
            salt = token.salt
        )
        unwrapFetchResponse(response, songId)
    }

    private fun unwrapFetchResponse(
        response: Response<LyricsFetchDto>,
        songId: String
    ): LyricsFetchDto {
        val code = response.code()
        if (response.isSuccessful) {
            return response.body()
                ?: throw LyricsException.ParseError("Empty response from lyrics server")
        }
        val rawError = response.errorBody()?.string().orEmpty()
        val decoded = decodeFetchError(rawError)
        if (code == HTTP_NOT_FOUND && decoded?.status == "not_found") {
            return decoded
        }
        if (code == HTTP_CONFLICT && (decoded?.status == "exists" || decoded == null)) {
            return decoded ?: LyricsFetchDto(songId = songId, status = "exists")
        }
        val detail = decoded?.detail ?: decoded?.message
        throw mapHttpCode(code, detail)
    }

    private fun decodeFetchError(rawError: String): LyricsFetchDto? {
        if (rawError.isBlank()) return null
        return runCatching { json.decodeFromString(LyricsFetchDto.serializer(), rawError) }
            .getOrNull()
    }

    private suspend fun <T> execute(
        baseUrl: String,
        call: suspend (CompanionLyricsService) -> T
    ): Result<T> = try {
        Result.success(call(getOrCreateService(baseUrl)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(mapFailure(e))
    }

    private fun getOrCreateService(baseUrl: String): CompanionLyricsService = synchronized(this) {
        val normalized = baseUrl.trim().trimEnd('/') + "/"
        val existing = cachedService
        if (existing != null && cachedUrl == normalized) {
            return@synchronized existing
        }
        val created = Retrofit.Builder()
            .baseUrl(normalized)
            .client(lyricsHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(CompanionLyricsService::class.java)
        cachedUrl = normalized
        cachedService = created
        created
    }

    private fun mapFailure(throwable: Throwable): LyricsException = when (throwable) {
        is LyricsException -> throwable
        is HttpException -> {
            val rawError = runCatching { throwable.response()?.errorBody()?.string() }
                .getOrNull()
                .orEmpty()
            val detail = decodeFetchError(rawError)?.let { it.detail ?: it.message }
            mapHttpCode(throwable.code(), detail)
        }
        is SocketTimeoutException -> LyricsException.TimeoutError(
            detail = "Lyrics request timed out. Please try again.",
            cause = throwable
        )
        is IOException -> LyricsException.NetworkError(
            detail = "Cannot reach server over Tailscale. Check Tailscale VPN.",
            cause = throwable
        )
        is SerializationException -> LyricsException.ParseError(
            detail = "Invalid response from lyrics server"
        )
        else -> LyricsException.ParseError(
            detail = throwable.message ?: "Unexpected lyrics error"
        )
    }

    private fun mapHttpCode(code: Int, detail: String?): LyricsException = when (code) {
        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> LyricsException.Unauthorized(
            detail = "Session expired or invalid credentials (HTTP $code)"
        )
        else -> {
            val fallback = if (code == HTTP_NOT_FOUND) {
                "Track not found on server (HTTP 404)"
            } else {
                "Lyrics request failed (HTTP $code)"
            }
            LyricsException.HttpError(
                statusCode = code,
                detail = detail?.takeIf { it.isNotBlank() } ?: fallback
            )
        }
    }
}
