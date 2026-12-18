package com.akramhub.music.lyrics

import com.akramhub.music.auth.SubsonicToken

interface LyricsClient {
    suspend fun getLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String
    ): Result<LyricsReadDto>

    suspend fun fetchLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String,
        force: Boolean = false
    ): Result<LyricsFetchDto>

    suspend fun saveLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String,
        request: LyricsSaveRequestDto
    ): Result<LyricsSaveResponseDto>
}
