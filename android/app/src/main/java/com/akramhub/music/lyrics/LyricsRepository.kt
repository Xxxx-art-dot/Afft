package com.akramhub.music.lyrics

import com.akramhub.music.auth.SessionRepository
import com.akramhub.music.auth.StoredSession
import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

interface LyricsRepository {
    suspend fun getLyrics(songId: String): Result<LyricsDocument>

    suspend fun fetchLyrics(songId: String, force: Boolean = false): Result<LyricsDocument>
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
                        lrcPath = dto.lrcPath
                    )
                } else if (!content.isNullOrBlank()) {
                    LyricsDocument.Plain(songId = songId, text = content.trim())
                } else {
                    LyricsDocument.Missing(songId = songId)
                }
            }
            "plain" -> if (!content.isNullOrBlank()) {
                LyricsDocument.Plain(songId = songId, text = content.trim())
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
}
