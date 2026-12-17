package com.akramhub.music

import com.akramhub.music.auth.SessionRepository
import com.akramhub.music.auth.StoredSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

class FakeSessionRepository(
    initial: StoredSession? = null,
) : SessionRepository {
    private val state = MutableStateFlow(initial)
    override val sessionFlow: Flow<StoredSession?> = state.asStateFlow()

    val current: StoredSession?
        get() = state.value

    override suspend fun saveSession(session: StoredSession) {
        state.value = session
    }

    override suspend fun clearSession() {
        state.value = null
    }
}
