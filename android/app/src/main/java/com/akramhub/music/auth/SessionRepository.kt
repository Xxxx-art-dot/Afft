package com.akramhub.music.auth

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class StoredSession(
    val serverUrl: String,
    val username: String,
    val password: String,
    val companionVerified: Boolean = false,
) {
    override fun toString(): String =
        "StoredSession(serverUrl='$serverUrl', username='$username', " +
            "password='***', companionVerified=$companionVerified)"
}

interface SessionRepository {
    val sessionFlow: Flow<StoredSession?>

    suspend fun saveSession(session: StoredSession)

    suspend fun clearSession()
}
