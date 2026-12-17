package com.akramhub.music.subsonic

import com.akramhub.music.auth.SubsonicToken

interface SubsonicClient {
    suspend fun getArtists(
        baseUrl: String,
        username: String,
        token: SubsonicToken
    ): Result<List<SubsonicArtist>>

    suspend fun getArtist(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        artistId: String
    ): Result<SubsonicArtistDetail>

    suspend fun getAlbumList(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        type: AlbumListType = AlbumListType.NEWEST,
        size: Int = 20,
        offset: Int = 0
    ): Result<List<SubsonicAlbum>>

    suspend fun getAlbum(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        albumId: String
    ): Result<SubsonicAlbumDetail>

    suspend fun search3(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        query: String,
        artistCount: Int = 20,
        albumCount: Int = 20,
        songCount: Int = 50,
        artistOffset: Int = 0,
        albumOffset: Int = 0,
        songOffset: Int = 0
    ): Result<SubsonicSearchResult>
}
