package com.akramhub.music.ui.common

import androidx.lifecycle.ViewModel
import com.akramhub.music.subsonic.SubsonicRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class CoverArtViewModel @Inject constructor(
    private val repository: SubsonicRepository
) :
    ViewModel() {
    val resolver = CoverArtUrlResolver { coverArtId, sizePx ->
        repository.getCoverArtUrl(coverArtId, sizePx)
    }
}
