package com.akramhub.music.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SubsonicError(
    val code: Int? = null,
    val message: String? = null,
)

@Serializable
data class SubsonicPingResponse(
    val status: String,
    val error: SubsonicError? = null,
)

@Serializable
data class SubsonicPingEnvelope(
    @SerialName("subsonic-response")
    val subsonicResponse: SubsonicPingResponse,
)

@Serializable
data class CompanionAuthMeResponse(
    val username: String,
    val authenticated: Boolean,
)
