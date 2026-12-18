package com.akramhub.music.lyrics

private const val MILLIS_PER_MINUTE = 60_000L
private const val MILLIS_PER_SECOND = 1_000L

object LrcParser {
    private val lineTimestampRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val offsetTagRegex = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    private val metadataTagRegex = Regex("""^\[[a-zA-Z]+:.*]$""")
    private val inlineWordTagRegex = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")

    fun parse(rawContent: String?): List<LyricLine> {
        if (rawContent.isNullOrBlank()) return emptyList()
        val normalized = rawContent.removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        val rawLines = normalized.split('\n')

        var offsetMs = 0L
        for (rawLine in rawLines) {
            val trimmed = rawLine.trim()
            val offsetMatch = offsetTagRegex.matchEntire(trimmed)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
            }
        }

        val parsed = mutableListOf<LyricLine>()
        for (rawLine in rawLines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || metadataTagRegex.matches(trimmed)) continue
            val (timestamps, remainder) = extractLeadingTimestamps(trimmed)
            if (timestamps.isEmpty()) continue
            val lyricText = inlineWordTagRegex.replace(remainder, "").trim()
            if (lyricText.isEmpty()) continue
            for (timestampMs in timestamps) {
                val adjusted = (timestampMs - offsetMs).coerceAtLeast(0L)
                parsed += LyricLine(timestampMs = adjusted, text = lyricText)
            }
        }
        return parsed.sortedBy { it.timestampMs }
    }

    fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty() || positionMs < lines.first().timestampMs) return -1
        var low = 0
        var high = lines.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timestampMs <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    fun detectLineDirection(text: String): LyricDirection {
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            when (Character.getDirectionality(codePoint)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return LyricDirection.RTL
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return LyricDirection.LTR
            }
        }
        return LyricDirection.NEUTRAL
    }

    fun detectDominantDirection(lines: List<String>): LyricDirection {
        var rtlCount = 0
        var ltrCount = 0
        for (line in lines) {
            when (detectLineDirection(line)) {
                LyricDirection.RTL -> rtlCount += 1
                LyricDirection.LTR -> ltrCount += 1
                LyricDirection.NEUTRAL -> Unit
            }
        }
        return when {
            rtlCount > ltrCount -> LyricDirection.RTL
            ltrCount > rtlCount -> LyricDirection.LTR
            else -> LyricDirection.NEUTRAL
        }
    }

    private fun extractLeadingTimestamps(line: String): Pair<List<Long>, String> {
        val timestamps = mutableListOf<Long>()
        var cursor = 0
        while (cursor < line.length) {
            val match = lineTimestampRegex.matchAt(line, cursor) ?: break
            val minutes = match.groupValues[1].toLongOrNull() ?: break
            val seconds = match.groupValues[2].toLongOrNull() ?: break
            val fractionRaw = match.groupValues[3]
            val millis = parseFractionMillis(fractionRaw)
            timestamps += (minutes * MILLIS_PER_MINUTE) + (seconds * MILLIS_PER_SECOND) + millis
            cursor = match.range.last + 1
        }
        return timestamps to line.substring(cursor)
    }

    private fun parseFractionMillis(fraction: String): Long = when (fraction.length) {
        0 -> 0L
        1 -> (fraction.toLongOrNull() ?: 0L) * 100L
        2 -> (fraction.toLongOrNull() ?: 0L) * 10L
        else -> fraction.take(3).toLongOrNull() ?: 0L
    }
}
