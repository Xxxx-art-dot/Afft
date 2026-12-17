package com.akramhub.music.auth

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EncryptedDataStoreSessionRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    private val cryptoCipher: CryptoCipher,
    private val json: Json
) :
    SessionRepository {
    override val sessionFlow: Flow<StoredSession?> = dataStore.data.map { prefs ->
        val encoded = prefs[ENCRYPTED_SESSION_KEY] ?: return@map null
        decodeAndDecrypt(encoded)
    }

    override suspend fun saveSession(session: StoredSession) {
        val rawJson = json.encodeToString(StoredSession.serializer(), session)
        val encrypted = cryptoCipher.encrypt(rawJson.toByteArray(Charsets.UTF_8))
        val encoded = Base64.getEncoder().encodeToString(encrypted)
        dataStore.edit { prefs ->
            prefs[ENCRYPTED_SESSION_KEY] = encoded
        }
    }

    override suspend fun clearSession() {
        dataStore.edit { prefs ->
            prefs.remove(ENCRYPTED_SESSION_KEY)
        }
    }

    private fun decodeAndDecrypt(encoded: String): StoredSession? = try {
        val encrypted = Base64.getDecoder().decode(encoded)
        val plaintext = cryptoCipher.decrypt(encrypted).toString(Charsets.UTF_8)
        json.decodeFromString(StoredSession.serializer(), plaintext)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: SerializationException) {
        null
    }

    private companion object {
        val ENCRYPTED_SESSION_KEY = stringPreferencesKey("encrypted_session")
    }
}
