package com.akramhub.music.lyrics

import com.akramhub.music.auth.SessionRepository
import com.akramhub.music.auth.StoredSession
import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

private const val HTTP_BAD_REQUEST = 400
private const val HTTP_NOT_FOUND = 404
private const val HTTP_CONFLICT = 409
private const val HTTP_PAYLOAD_TOO_LARGE = 413

interface LyricsRepository {
    suspend fun getLyrics(songId: String): Result<LyricsDocument>

    suspend fun fetchLyrics(songId: String, force: Boolean = false): Result<LyricsDocument>

    suspend fun saveLyrics(
        songId: String,
        content: String,
        overwrite: Boolean = true,
        allowDowngrade: Boolean = false,
        fullScan: Boolean = false
    ): Result<SavedLyrics>
}

@Singleton
class DefaultLyricsRepository @Inject constructor(
    private val client: LyricsClient,
    private val sessionRepository: SessionRepository
) : LyricsRepository {
    override suspend fun getLyrics(songId: String): Result<LyricsDocument> {
        val trimmedId = songId.trim()
        if (trimmedId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Song ID must not be blank"))
        }
        return withSession { session, token ->
            client.getLyrics(
                baseUrl = session.serverUrl,
                username = session.username,
                token = token,
                songId = trimmedId
            ).mapCatching { dto -> mapReadDto(trimmedId, dto) }
        }
    }

    override suspend fun fetchLyrics(songId: String, force: Boolean): Result<LyricsDocument> {
        val trimmedId = songId.trim()
        if (trimmedId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Song ID must not be blank"))
        }
        return withSession { session, token ->
            client.fetchLyrics(
                baseUrl = session.serverUrl,
                username = session.username,
                token = token,
                songId = trimmedId,
                force = force
            ).mapCatching { dto -> mapFetchDto(trimmedId, dto) }
        }
    }

    override suspend fun saveLyrics(
        songId: String,
        content: String,
        overwrite: Boolean,
        allowDowngrade: Boolean,
        fullScan: Boolean
    ): Result<SavedLyrics> {
        val trimmedId = songId.trim()
        if (trimmedId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Song ID must not be blank"))
        }
        val normalized = LrcFormatter.normalizeText(content)
        if ('\u0000' in content) {
            return Result.failure(
                LyricsException.ValidationError("Lyrics content must not contain null bytes")
            )
        }
        if (normalized.isBlank()) {
            return Result.failure(
                LyricsException.ValidationError("Lyrics content must not be empty")
            )
        }
        if (LrcFormatter.utf8ByteCount(content) > MAX_MANUAL_LRC_BYTES) {
            return Result.failure(
                LyricsException.PayloadTooLarge("Lyrics exceed the 256 KiB limit")
            )
        }
        val request = LyricsSaveRequestDto(
            content = content,
            overwrite = overwrite,
            allowDowngrade = allowDowngrade,
            fullScan = fullScan
        )
        return withSession { session, token ->
            val raw = client.saveLyrics(
                baseUrl = session.serverUrl,
                username = session.username,
                token = token,
                songId = trimmedId,
                request = request
            )
            raw.fold(
                onSuccess = { dto -> runCatching { mapSaveDto(trimmedId, content, dto) } },
                onFailure = { error -> Result.failure(mapSaveError(error)) }
            )
        }
    }

    private suspend fun <T> withSession(
        block: suspend (session: StoredSession, token: SubsonicToken) -> Result<T>
    ): Result<T> {
        val session = sessionRepository.sessionFlow.first()
            ?: return Result.failure(LyricsException.NotAuthenticated())
        val token = SubsonicAuth.createToken(session.password)
        return block(session, token)
    }

    private fun mapReadDto(songId: String, dto: LyricsReadDto): LyricsDocument {
        val content = dto.content?.removePrefix("\uFEFF")
        return when (dto.status.lowercase()) {
            "synced" -> {
                val lines = LrcParser.parse(content)
                if (lines.isNotEmpty()) {
                    LyricsDocument.Synced(
                        songId = songId,
                        lines = lines,
                        source = LyricsSource.LOCAL,
                        lrcPath = dto.lrcPath,
                        updatedAt = dto.updatedAt
                    )
                } else if (!content.isNullOrBlank()) {
                    LyricsDocument.Plain(
                        songId = songId,
                        text = content.trim(),
                        updatedAt = dto.updatedAt
                    )
                } else {
                    LyricsDocument.Missing(songId = songId)
                }
            }
            "plain" -> if (!content.isNullOrBlank()) {
                LyricsDocument.Plain(
                    songId = songId,
                    text = content.trim(),
                    updatedAt = dto.updatedAt
                )
            } else {
                LyricsDocument.Missing(songId = songId)
            }
            "missing" -> LyricsDocument.Missing(songId = songId)
            else -> throw LyricsException.ParseError("Unknown lyrics status: ${dto.status}")
        }
    }

    private fun mapFetchDto(songId: String, dto: LyricsFetchDto): LyricsDocument {
        val source = if (dto.source.equals("lrclib", ignoreCase = true)) {
            LyricsSource.LRCLIB
        } else {
            LyricsSource.LOCAL
        }
        return when (dto.status?.lowercase()) {
            "synced" -> {
                val lines = LrcParser.parse(dto.syncedLyrics)
                if (lines.isEmpty()) {
                    throw LyricsException.ParseError("Server returned synced status with no lines")
                }
                LyricsDocument.Synced(
                    songId = songId,
                    lines = lines,
                    source = source,
                    lrcPath = dto.lrcPath
                )
            }
            "plain" -> {
                val plain = dto.plainLyrics?.trim().orEmpty()
                if (plain.isEmpty()) {
                    LyricsDocument.NotFound(songId = songId, message = dto.message)
                } else {
                    LyricsDocument.Plain(
                        songId = songId,
                        text = plain,
                        source = source,
                        message = dto.message
                    )
                }
            }
            "instrumental" -> LyricsDocument.Instrumental(songId = songId, message = dto.message)
            "not_found" -> LyricsDocument.NotFound(songId = songId, message = dto.message)
            "exists" -> LyricsDocument.Exists(
                songId = songId,
                existingStatus = dto.existingStatus,
                message = dto.message
            )
            else -> throw LyricsException.ParseError("Unknown lyrics fetch status: ${dto.status}")
        }
    }

    private fun mapSaveDto(
        songId: String,
        content: String,
        dto: LyricsSaveResponseDto
    ): SavedLyrics {
        val status = dto.status.lowercase()
        val document = when (status) {
            "synced" -> {
                val lines = LrcParser.parse(content)
                if (lines.isEmpty()) {
                    throw LyricsException.ParseError("Server returned synced status with no lines")
                }
                LyricsDocument.Synced(
                    songId = songId,
                    lines = lines,
                    source = LyricsSource.LOCAL,
                    lrcPath = dto.lrcPath,
                    updatedAt = dto.updatedAt
                )
            }
            "plain" -> LyricsDocument.Plain(
                songId = songId,
                text = LrcFormatter.normalizeText(content).trim(),
                source = LyricsSource.LOCAL,
                updatedAt = dto.updatedAt
            )
            else -> throw LyricsException.ParseError("Unknown lyrics save status: ${dto.status}")
        }
        return SavedLyrics(
            songId = songId,
            status = status,
            lrcPath = dto.lrcPath,
            sizeBytes = dto.sizeBytes,
            updatedAt = dto.updatedAt,
            overwritten = dto.overwritten,
            existingStatus = dto.existingStatus,
            scanTriggered = dto.scanTriggered,
            document = document
        )
    }

    private fun mapSaveError(error: Throwable): Throwable {
        if (error !is LyricsException.HttpError) return error
        val detail = error.message?.takeIf { it.isNotBlank() } ?: "Lyrics request failed"
        return when (error.statusCode) {
            HTTP_BAD_REQUEST -> LyricsException.ValidationError(detail)
            HTTP_NOT_FOUND -> LyricsException.NotFound(detail)
            HTTP_PAYLOAD_TOO_LARGE -> LyricsException.PayloadTooLarge(detail)
            HTTP_CONFLICT -> if (isDowngradeConflict(detail)) {
                LyricsException.DowngradeRequired(detail)
            } else {
                LyricsException.Conflict(detail)
            }
            else -> error
        }
    }

    private fun isDowngradeConflict(detail: String): Boolean {
        if (detail.contains("allow_downgrade", ignoreCase = true)) return true
        val mentionsSynced = detail.contains("synced", ignoreCase = true)
        val mentionsPlain = detail.contains("plain", ignoreCase = true)
        return mentionsSynced && mentionsPlain
    }
}
