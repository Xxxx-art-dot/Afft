package com.akramhub.music.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.akramhub.music.auth.AuthGateway
import com.akramhub.music.auth.ServerUrlValidator
import com.akramhub.music.auth.SessionRepository
import com.akramhub.music.auth.StoredSession
import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.UrlValidationResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LoginUiState(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val verifyCompanionApi: Boolean = true,
    val isLoading: Boolean = false,
    val urlError: String? = null,
    val errorMessage: String? = null,
)

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val authGateway: AuthGateway,
    private val sessionRepository: SessionRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    fun onServerUrlChange(value: String) {
        _uiState.update { it.copy(serverUrl = value, urlError = null, errorMessage = null) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value, errorMessage = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value, errorMessage = null) }
    }

    fun onVerifyCompanionToggle(enabled: Boolean) {
        _uiState.update { it.copy(verifyCompanionApi = enabled, errorMessage = null) }
    }

    fun signIn() {
        val current = _uiState.value
        if (current.isLoading) return

        val urlResult = ServerUrlValidator.validate(current.serverUrl)
        if (urlResult is UrlValidationResult.Invalid) {
            _uiState.update { it.copy(urlError = urlResult.message, errorMessage = null) }
            return
        }
        val normalizedUrl = (urlResult as UrlValidationResult.Valid).normalizedUrl

        val trimmedUsername = current.username.trim()
        if (trimmedUsername.isEmpty() || current.password.isEmpty()) {
            _uiState.update {
                it.copy(errorMessage = "Username and password are required")
            }
            return
        }

        _uiState.update {
            it.copy(
                serverUrl = normalizedUrl,
                username = trimmedUsername,
                isLoading = true,
                urlError = null,
                errorMessage = null,
            )
        }

        viewModelScope.launch {
            val pingToken = SubsonicAuth.createToken(current.password)
            val pingResult = authGateway.pingNavidrome(
                baseUrl = normalizedUrl,
                username = trimmedUsername,
                token = pingToken,
            )
            if (pingResult.isFailure) {
                val message = pingResult.exceptionOrNull()?.message ?: "Sign-in failed"
                _uiState.update { it.copy(isLoading = false, errorMessage = message) }
                return@launch
            }

            var companionVerified = false
            if (current.verifyCompanionApi) {
                val apiToken = SubsonicAuth.createToken(current.password)
                val companionResult = authGateway.verifyCompanionApi(
                    baseUrl = normalizedUrl,
                    username = trimmedUsername,
                    token = apiToken,
                )
                if (companionResult.isFailure) {
                    val message = companionResult.exceptionOrNull()?.message
                        ?: "Companion API verification failed"
                    _uiState.update { it.copy(isLoading = false, errorMessage = message) }
                    return@launch
                }
                companionVerified = companionResult.getOrNull()?.authenticated == true
            }

            sessionRepository.saveSession(
                StoredSession(
                    serverUrl = normalizedUrl,
                    username = trimmedUsername,
                    password = current.password,
                    companionVerified = companionVerified,
                ),
            )
            _uiState.update { it.copy(isLoading = false, password = "") }
        }
    }
}
