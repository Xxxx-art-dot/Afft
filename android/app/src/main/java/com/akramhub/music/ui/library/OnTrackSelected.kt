package com.akramhub.music.ui.library

import com.akramhub.music.subsonic.SubsonicSong

/**
 * Hook invoked when the user taps a track. [queue] is the ordered list the track was picked from
 * (album tracks or search results). Wired to the Media3 playback controller.
 */
typealias OnTrackSelected = (song: SubsonicSong, queue: List<SubsonicSong>) -> Unit
