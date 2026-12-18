package com.akramhub.music.lyrics

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class LyricDirection {
    LTR,
    RTL,
    NEUTRAL
}

data class LyricLine(val timestampMs: Long, val text: String)

enum class LyricsSource {
    LOCAL,
    LRCLIB
}

sealed interface LyricsDocument {
    data class Synced(
        val songId: String,
        val lines: List<LyricLine>,
        val source: LyricsSource = LyricsSource.LOCAL,
        val lrcPath: String? = null,
        val updatedAt: String? = null
    ) : LyricsDocument

    data class Plain(
        val songId: String,
        val text: String,
        val source: LyricsSource = LyricsSource.LOCAL,
        val message: String? = null,
        val updatedAt: String? = null
    ) : LyricsDocument

    data class Instrumental(val songId: String, val message: String? = null) : LyricsDocument

    data class Missing(val songId: String) : LyricsDocument

    data class NotFound(val songId: String, val message: String? = null) : LyricsDocument

    data class Exists(
        val songId: String,
        val existingStatus: String? = null,
        val message: String? = null
    ) : LyricsDocument
}

data class SavedLyrics(
    val songId: String,
    val status: String,
    val lrcPath: String,
    val sizeBytes: Int,
    val updatedAt: String,
    val overwritten: Boolean,
    val existingStatus: String,
    val scanTriggered: Boolean,
    val document: LyricsDocument
)

sealed class LyricsException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause) {
    class NotAuthenticated : LyricsException("Not signed in")

    class Unauthorized(detail: String = "Invalid username or password") : LyricsException(detail)

    class ValidationError(detail: String) : LyricsException(detail)

    class NotFound(detail: String) : LyricsException(detail)

    class PayloadTooLarge(detail: String) : LyricsException(detail)

    class DowngradeRequired(detail: String) : LyricsException(detail)

    class Conflict(detail: String) : LyricsException(detail)

    class HttpError(val statusCode: Int, detail: String) : LyricsException(detail)

    class NetworkError(detail: String, cause: Throwable) : LyricsException(detail, cause)

    class TimeoutError(detail: String, cause: Throwable) : LyricsException(detail, cause)

    class ParseError(detail: String) : LyricsException(detail)
}

@Serializable
data class LyricsReadDto(
    @SerialName("song_id")
    val songId: String,
    val status: String,
    @SerialName("lrc_path")
    val lrcPath: String? = null,
    val content: String? = null,
    @SerialName("size_bytes")
    val sizeBytes: Int = 0,
    @SerialName("updated_at")
    val updatedAt: String? = null
)

@Serializable
data class LyricsFetchDto(
    @SerialName("song_id")
    val songId: String? = null,
    val status: String? = null,
    val saved: Boolean = false,
    val overwritten: Boolean = false,
    @SerialName("preserved_existing")
    val preservedExisting: Boolean = false,
    @SerialName("existing_status")
    val existingStatus: String? = null,
    val instrumental: Boolean = false,
    val source: String? = null,
    @SerialName("lrc_path")
    val lrcPath: String? = null,
    @SerialName("synced_lyrics")
    val syncedLyrics: String? = null,
    @SerialName("plain_lyrics")
    val plainLyrics: String? = null,
    val message: String? = null,
    val detail: String? = null
)

@Serializable
data class LyricsSaveRequestDto(
    val content: String,
    val overwrite: Boolean,
    @SerialName("allow_downgrade")
    val allowDowngrade: Boolean,
    @SerialName("full_scan")
    val fullScan: Boolean
)

@Serializable
data class LyricsSaveResponseDto(
    @SerialName("song_id")
    val songId: String,
    val status: String,
    val saved: Boolean = true,
    val overwritten: Boolean = false,
    @SerialName("existing_status")
    val existingStatus: String = "missing",
    @SerialName("lrc_path")
    val lrcPath: String,
    @SerialName("size_bytes")
    val sizeBytes: Int,
    @SerialName("updated_at")
    val updatedAt: String,
    @SerialName("saved_by")
    val savedBy: String,
    @SerialName("scan_triggered")
    val scanTriggered: Boolean = false,
    val scanning: Boolean = false,
    @SerialName("scan_count")
    val scanCount: Int? = null
)
