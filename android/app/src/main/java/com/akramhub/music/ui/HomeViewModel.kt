package com.akramhub.music.ui

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Named

data class HomeUiState(
    val appTitle: String = "AKRAM HUB",
    val versionName: String,
    val isServerConfigured: Boolean = false,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    @Named("appVersion") versionName: String,
) : ViewModel() {
    private val _uiState = MutableStateFlow(HomeUiState(versionName = versionName))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()
}
