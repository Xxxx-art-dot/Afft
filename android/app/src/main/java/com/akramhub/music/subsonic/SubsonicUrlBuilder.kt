package com.akramhub.music.subsonic

import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object SubsonicUrlBuilder {
    fun authQueryParams(
        username: String,
        token: SubsonicToken,
        includeJsonFormat: Boolean = true
    ): Map<String, String> = buildMap {
        put("u", username)
        put("t", token.token)
        put("s", token.salt)
        put("v", SubsonicAuth.API_VERSION)
        put("c", SubsonicAuth.CLIENT_NAME)
        if (includeJsonFormat) {
            put("f", "json")
        }
    }

    fun coverArtUrl(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        coverArtId: String?,
        size: Int? = null
    ): String? {
        if (coverArtId.isNullOrBlank()) return null
        val normalized = baseUrl.trim().trimEnd('/') + "/rest/getCoverArt.view"
        val builder = normalized.toHttpUrlOrNull()?.newBuilder() ?: return null
        builder.addQueryParameter("id", coverArtId)
        if (size != null && size > 0) {
            builder.addQueryParameter("size", size.toString())
        }
        authQueryParams(
            username = username,
            token = token,
            includeJsonFormat = false
        ).forEach { (key, value) ->
            builder.addQueryParameter(key, value)
        }
        return builder.build().toString()
    }

    fun streamUrl(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String?,
        maxBitRate: Int? = null,
        format: String? = null
    ): String? {
        val trimmedId = songId?.trim()
        if (trimmedId.isNullOrEmpty()) return null
        val normalized = baseUrl.trim().trimEnd('/') + "/rest/stream.view"
        val builder = normalized.toHttpUrlOrNull()?.newBuilder() ?: return null
        builder.addQueryParameter("id", trimmedId)
        if (maxBitRate != null && maxBitRate > 0) {
            builder.addQueryParameter("maxBitRate", maxBitRate.toString())
        }
        val trimmedFormat = format?.trim()
        if (!trimmedFormat.isNullOrEmpty()) {
            builder.addQueryParameter("format", trimmedFormat)
        }
        authQueryParams(
            username = username,
            token = token,
            includeJsonFormat = false
        ).forEach { (key, value) ->
            builder.addQueryParameter(key, value)
        }
        return builder.build().toString()
    }
}
