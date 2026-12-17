package com.akramhub.music.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.akramhub.music.auth.SessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Named

data class HomeUiState(
    val appTitle: String = "AKRAM HUB",
    val versionName: String,
    val isSessionLoaded: Boolean = false,
    val isServerConfigured: Boolean = false,
    val serverUrl: String? = null,
    val username: String? = null,
    val companionVerified: Boolean = false,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    @Named("appVersion") private val versionName: String,
    private val sessionRepository: SessionRepository,
) : ViewModel() {
    val uiState: StateFlow<HomeUiState> = sessionRepository.sessionFlow
        .map { session ->
            HomeUiState(
                versionName = versionName,
                isSessionLoaded = true,
                isServerConfigured = session != null,
                serverUrl = session?.serverUrl,
                username = session?.username,
                companionVerified = session?.companionVerified == true,
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = HomeUiState(versionName = versionName),
        )

    fun signOut() {
        viewModelScope.launch {
            sessionRepository.clearSession()
        }
    }
}
