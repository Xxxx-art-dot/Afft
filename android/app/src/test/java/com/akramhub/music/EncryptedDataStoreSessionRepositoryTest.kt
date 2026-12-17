package com.akramhub.music

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.akramhub.music.auth.CryptoCipher
import com.akramhub.music.auth.EncryptedDataStoreSessionRepository
import com.akramhub.music.auth.StoredSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class XorTestCipher : CryptoCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray = ByteArray(plaintext.size) { idx ->
        (plaintext[idx].toInt() xor 0x5A).toByte()
    }

    override fun decrypt(payload: ByteArray): ByteArray = ByteArray(payload.size) { idx ->
        (payload[idx].toInt() xor 0x5A).toByte()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class EncryptedDataStoreSessionRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTripsEncryptedSessionAndClears() = runTest {
        val dsFile = File(tempFolder.root, "session.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { dsFile },
        )
        val repo = EncryptedDataStoreSessionRepository(
            dataStore = dataStore,
            cryptoCipher = XorTestCipher(),
            json = Json { ignoreUnknownKeys = true },
        )

        assertNull(repo.sessionFlow.first())

        val session = StoredSession(
            serverUrl = "https://music.tail77353b.ts.net",
            username = "akram",
            password = "super-secret-password",
            companionVerified = true,
        )
        repo.saveSession(session)

        assertFalse(session.toString().contains("super-secret-password"))
        assertEquals(session, repo.sessionFlow.first())

        val rawPrefs = dataStore.data.first()
        val storedString = rawPrefs[stringPreferencesKey("encrypted_session")].orEmpty()
        assertFalse(storedString.contains("super-secret-password"))

        repo.clearSession()
        assertNull(repo.sessionFlow.first())
    }

    @Test
    fun corruptedPayloadReturnsNullInsteadOfCrashing() = runTest {
        val dsFile = File(tempFolder.root, "corrupt.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { dsFile },
        )
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("encrypted_session")] = "not-valid-base64!"
        }
        val repo = EncryptedDataStoreSessionRepository(
            dataStore = dataStore,
            cryptoCipher = XorTestCipher(),
            json = Json { ignoreUnknownKeys = true },
        )

        assertNull(repo.sessionFlow.first())
    }
}
