package com.akramhub.music

import com.akramhub.music.lyrics.EditableLyricLine
import com.akramhub.music.lyrics.LrcFormatter
import com.akramhub.music.lyrics.LrcParser
import com.akramhub.music.lyrics.LyricLine
import com.akramhub.music.lyrics.MAX_MANUAL_LRC_BYTES
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class LrcFormatterTest {
    @Test
    fun splitsLinesNormalizingBomCrlfAndDroppingBlanks() {
        val raw = "\uFEFF  يا رايح وين مسافر  \r\n" +
            "   \r\n" +
            "\tC'est la vie\r" +
            "\r" +
            "  3ach9i fi bladi  \n\n"

        assertEquals(
            listOf("يا رايح وين مسافر", "C'est la vie", "3ach9i fi bladi"),
            LrcFormatter.splitLines(raw)
        )
        assertEquals(emptyList<String>(), LrcFormatter.splitLines("\uFEFF  \r\n\t "))
    }

    @Test
    fun stripsLeadingTimestampsAndPreservesNonTimestampBrackets() {
        val raw = "\uFEFF[00:01] Whole\r\n" +
            "[00:02.50]   Centiseconds  \n" +
            "[01:05.345]Milliseconds\n" +
            "[02:10:25] Colon\n" +
            "[00:15.00][01:15.00] Chorus line\n" +
            "[Chorus]\n" +
            "[03:00.00]   \n"

        assertEquals(
            "Whole\nCentiseconds\nMilliseconds\nColon\nChorus line\n[Chorus]",
            LrcFormatter.stripTimestamps(raw)
        )

        val syncedLines = listOf(
            LyricLine(1_000L, "مزال سوفونير عندي"),
            LyricLine(5_000L, "Still in my heart")
        )
        assertEquals(
            "مزال سوفونير عندي\nStill in my heart",
            LrcFormatter.prefillFromSynced(syncedLines)
        )
    }

    @Test
    fun formatsTimestampsWithClampingCentisecondsAndLargeMinutes() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            assertEquals("[00:00.00]", LrcFormatter.formatTimestamp(-500L))
            assertEquals("[00:00.00]", LrcFormatter.formatTimestamp(0L))
            assertEquals("[00:00.99]", LrcFormatter.formatTimestamp(999L))
            assertEquals("[00:01.00]", LrcFormatter.formatTimestamp(1_000L))
            assertEquals("[00:59.99]", LrcFormatter.formatTimestamp(59_999L))
            assertEquals("[01:00.00]", LrcFormatter.formatTimestamp(60_000L))
            assertEquals("[01:05.34]", LrcFormatter.formatTimestamp(65_349L))
            assertEquals("[100:00.00]", LrcFormatter.formatTimestamp(6_000_000L))
            assertEquals("[125:05.42]", LrcFormatter.formatTimestamp(7_505_420L))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun formatsLrcRoundTrippingWithParserAndHandlesPartialStamps() {
        val stamped = listOf(
            EditableLyricLine(id = 1L, text = "  Second line ", timestampMs = 10_250L),
            EditableLyricLine(id = 2L, text = "يا دنيا", timestampMs = 1_500L),
            EditableLyricLine(id = 3L, text = "   ", timestampMs = 2_000L),
            EditableLyricLine(id = 4L, text = "Long track", timestampMs = 6_000_000L)
        )
        val formatted = LrcFormatter.formatLrc(stamped)
        assertEquals(
            "[00:01.50]يا دنيا\n[00:10.25]Second line\n[100:00.00]Long track\n",
            formatted
        )
        assertEquals(
            listOf(
                LyricLine(1_500L, "يا دنيا"),
                LyricLine(10_250L, "Second line"),
                LyricLine(6_000_000L, "Long track")
            ),
            LrcParser.parse(formatted)
        )

        val partial = listOf(
            EditableLyricLine(id = 1L, text = "Stamped", timestampMs = 5_000L),
            EditableLyricLine(id = 2L, text = "Unstamped", timestampMs = null)
        )
        assertEquals("[00:05.00]Stamped\nUnstamped\n", LrcFormatter.formatLrc(partial))
        assertEquals("", LrcFormatter.formatLrc(emptyList()))
    }

    @Test
    fun exportsPlainTextAndCountsExactUtf8Bytes() {
        assertEquals(
            "سطر أول\nLine two\n",
            LrcFormatter.formatPlain("\uFEFF سطر أول \r\n\nLine two")
        )
        assertEquals("", LrcFormatter.formatPlain("   \r\n  "))

        assertEquals(5, LrcFormatter.utf8ByteCount("hello"))
        assertEquals(8, LrcFormatter.utf8ByteCount("سلام"))
        assertEquals(4, LrcFormatter.utf8ByteCount("🎵"))
        assertEquals("0.0 / 256 KiB", LrcFormatter.formatKiBProgress(0))
        assertEquals("1.0 / 256 KiB", LrcFormatter.formatKiBProgress(1024))
        assertEquals("256.0 / 256 KiB", LrcFormatter.formatKiBProgress(MAX_MANUAL_LRC_BYTES))
        assertEquals("256.1 / 256 KiB", LrcFormatter.formatKiBProgress(MAX_MANUAL_LRC_BYTES + 1))
    }
}
