package com.akramhub.music.lyrics

import java.util.Locale
import kotlin.math.ceil

const val MAX_MANUAL_LRC_BYTES = 256 * 1024

private const val MILLIS_PER_CENTISECOND = 10L
private const val CENTISECONDS_PER_SECOND = 100L
private const val SECONDS_PER_MINUTE = 60L
private const val BYTES_PER_KIB = 1024.0
private const val TENTHS_SCALE = 10.0
private const val MAX_MANUAL_LRC_KIB = 256

data class EditableLyricLine(val id: Long, val text: String, val timestampMs: Long? = null)

object LrcFormatter {
    private val leadingTimestampRegex = Regex("""^\s*(?:\[\d+:\d{2}(?:[.:]\d{1,3})?]\s*)+""")

    fun normalizeText(raw: String): String = raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .trimStart('\uFEFF')

    fun stripLeadingTimestamps(line: String): String = leadingTimestampRegex.replaceFirst(line, "")

    fun stripTimestamps(raw: String): String = normalizeText(raw)
        .split('\n')
        .joinToString("\n") { line -> stripLeadingTimestamps(line).trim() }
        .trim()

    fun prefillFromSynced(lines: List<LyricLine>): String = lines
        .map { stripLeadingTimestamps(it.text).trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

    fun prefillFromPlain(lines: List<String>): String = stripTimestamps(lines.joinToString("\n"))

    fun splitLines(raw: String): List<String> = normalizeText(raw)
        .split('\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    fun formatTimestamp(positionMs: Long): String {
        val clampedMs = positionMs.coerceAtLeast(0L)
        val totalCentiseconds = clampedMs / MILLIS_PER_CENTISECOND
        val centiseconds = totalCentiseconds % CENTISECONDS_PER_SECOND
        val totalSeconds = totalCentiseconds / CENTISECONDS_PER_SECOND
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        val minutes = totalSeconds / SECONDS_PER_MINUTE
        return "[%02d:%02d.%02d]".format(Locale.ROOT, minutes, seconds, centiseconds)
    }

    fun formatLrc(lines: List<EditableLyricLine>): String {
        val cleaned = lines.mapNotNull { line ->
            val trimmed = line.text.trim()
            if (trimmed.isEmpty()) null else line.copy(text = trimmed)
        }
        if (cleaned.isEmpty()) return ""
        val allStamped = cleaned.all { it.timestampMs != null }
        val ordered = if (allStamped) {
            cleaned.sortedBy { it.timestampMs ?: 0L }
        } else {
            cleaned
        }
        val body = ordered.joinToString("\n") { line ->
            val ts = line.timestampMs
            if (ts != null) "${formatTimestamp(ts)}${line.text}" else line.text
        }
        return "$body\n"
    }

    fun formatPlain(raw: String): String {
        val lines = splitLines(raw)
        if (lines.isEmpty()) return ""
        return lines.joinToString("\n") + "\n"
    }

    fun utf8ByteCount(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    fun formatKiBProgress(bytes: Int): String {
        val safeBytes = bytes.coerceAtLeast(0)
        val tenths = ceil((safeBytes / BYTES_PER_KIB) * TENTHS_SCALE) / TENTHS_SCALE
        return "%.1f / %d KiB".format(Locale.ROOT, tenths, MAX_MANUAL_LRC_KIB)
    }
}
