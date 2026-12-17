package com.akramhub.music.auth

import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private interface SubsonicAndCompanionService {
    @GET("rest/ping.view")
    suspend fun ping(
        @Query("u") username: String,
        @Query("t") token: String,
        @Query("s") salt: String,
        @Query("v") version: String = SubsonicAuth.API_VERSION,
        @Query("c") client: String = SubsonicAuth.CLIENT_NAME,
        @Query("f") format: String = "json"
    ): SubsonicPingEnvelope

    @GET("api/auth/me")
    suspend fun companionAuthMe(
        @Header("X-Subsonic-User") username: String,
        @Header("X-Subsonic-Token") token: String,
        @Header("X-Subsonic-Salt") salt: String
    ): CompanionAuthMeResponse
}

@Singleton
class RetrofitAuthGateway @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) :
    AuthGateway {
    override suspend fun pingNavidrome(
        baseUrl: String,
        username: String,
        token: SubsonicToken
    ): Result<Unit> = runCatching {
        val service = createService(baseUrl)
        val envelope = service.ping(
            username = username,
            token = token.token,
            salt = token.salt
        )
        val response = envelope.subsonicResponse
        if (response.status != "ok") {
            val detail = response.error?.message ?: "Invalid username or password"
            error(detail)
        }
    }.recoverCatching { throwable ->
        throw IllegalStateException(
            mapNetworkError(throwable, "Navidrome login failed"),
            throwable
        )
    }

    override suspend fun verifyCompanionApi(
        baseUrl: String,
        username: String,
        token: SubsonicToken
    ): Result<CompanionAuthMeResponse> = runCatching {
        val service = createService(baseUrl)
        val response = service.companionAuthMe(
            username = username,
            token = token.token,
            salt = token.salt
        )
        if (!response.authenticated) {
            error("Companion API rejected credentials")
        }
        response
    }.recoverCatching { throwable ->
        throw IllegalStateException(
            mapNetworkError(throwable, "Companion API check failed"),
            throwable
        )
    }

    private fun createService(baseUrl: String): SubsonicAndCompanionService {
        val normalized = baseUrl.trimEnd('/') + "/"
        return Retrofit.Builder()
            .baseUrl(normalized)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SubsonicAndCompanionService::class.java)
    }

    private fun mapNetworkError(throwable: Throwable, fallback: String): String = when (throwable) {
        is HttpException -> when (throwable.code()) {
            401, 403 -> "Invalid username or password"
            else -> "$fallback (HTTP ${throwable.code()})"
        }
        is IOException -> "Cannot reach server over Tailscale. Check Tailscale VPN."
        else -> throwable.message ?: fallback
    }
}
