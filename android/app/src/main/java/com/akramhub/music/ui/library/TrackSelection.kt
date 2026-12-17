package com.akramhub.music.ui.library

import com.akramhub.music.subsonic.SubsonicSong

/**
 * Hook invoked when the user taps a track. [queue] is the ordered list the track was picked from
 * (album tracks or search results). Playback wiring (Media3) is added in step 4.4 part B.
 */
typealias OnTrackSelected = (song: SubsonicSong, queue: List<SubsonicSong>) -> Unit
