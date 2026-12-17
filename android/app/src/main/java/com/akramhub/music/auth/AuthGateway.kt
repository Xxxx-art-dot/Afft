package com.akramhub.music.auth

interface AuthGateway {
    suspend fun pingNavidrome(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
    ): Result<Unit>

    suspend fun verifyCompanionApi(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
    ): Result<CompanionAuthMeResponse>
}
