package com.akramhub.music

import com.akramhub.music.lyrics.LrcParser
import com.akramhub.music.lyrics.LyricDirection
import com.akramhub.music.lyrics.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Test

class LrcParserTest {
    @Test
    fun parsesTimestampsPrecisionBomMetadataAndCrlf() {
        val raw = "\uFEFF[ar:Cheb Khaled]\r\n" +
            "[ti:Didi]\r\n" +
            "[al:Khaled]\r\n" +
            "\r\n" +
            "[00:01] Whole second\r\n" +
            "[00:02.5] Tenths\r\n" +
            "[00:10.25] Centiseconds\r\n" +
            "[01:05.345] Milliseconds\r\n" +
            "[02:00:50] Colon fraction\r\n" +
            "[02:10.00]   \r\n" +
            "Untimed stray line\r\n"

        val lines = LrcParser.parse(raw)

        assertEquals(
            listOf(
                LyricLine(1_000L, "Whole second"),
                LyricLine(2_500L, "Tenths"),
                LyricLine(10_250L, "Centiseconds"),
                LyricLine(65_345L, "Milliseconds"),
                LyricLine(120_500L, "Colon fraction")
            ),
            lines
        )
    }

    @Test
    fun expandsMultipleTagsStripsInlineWordTagsAndSorts() {
        val raw = """
            [01:00.00][00:15.50]Chorus <00:15.80>line
            [00:05.00]Intro verse
            [00:30.00]Middle verse
        """.trimIndent()

        val lines = LrcParser.parse(raw)

        assertEquals(
            listOf(
                LyricLine(5_000L, "Intro verse"),
                LyricLine(15_500L, "Chorus line"),
                LyricLine(30_000L, "Middle verse"),
                LyricLine(60_000L, "Chorus line")
            ),
            lines
        )
    }

    @Test
    fun appliesOffsetTagAndClampsAtZero() {
        val sooner = LrcParser.parse("[offset:+500]\n[00:00.20]Early\n[00:10.00]Line\n")
        assertEquals(
            listOf(
                LyricLine(0L, "Early"),
                LyricLine(9_500L, "Line")
            ),
            sooner
        )

        val later = LrcParser.parse("[offset:-250]\n[00:10.00]Line\n")
        assertEquals(listOf(LyricLine(10_250L, "Line")), later)
    }

    @Test
    fun returnsEmptyForNullOrBlankInput() {
        assertEquals(emptyList<LyricLine>(), LrcParser.parse(null))
        assertEquals(emptyList<LyricLine>(), LrcParser.parse("   \n\t  "))
    }

    @Test
    fun preservesArabicAndLatinLyrics() {
        val raw = "[00:04.20] يا رايح وين مسافر\n[00:09.00] On ira là où la dalle nous mène\n"

        val lines = LrcParser.parse(raw)

        assertEquals(2, lines.size)
        assertEquals("يا رايح وين مسافر", lines[0].text)
        assertEquals("On ira là où la dalle nous mène", lines[1].text)
    }

    @Test
    fun findsActiveLineIndexAcrossBoundaries() {
        val lines = listOf(
            LyricLine(5_000L, "First"),
            LyricLine(10_000L, "Second A"),
            LyricLine(10_000L, "Second B"),
            LyricLine(20_000L, "Third")
        )

        assertEquals(-1, LrcParser.findActiveLineIndex(emptyList(), 5_000L))
        assertEquals(-1, LrcParser.findActiveLineIndex(lines, 0L))
        assertEquals(-1, LrcParser.findActiveLineIndex(lines, 4_999L))
        assertEquals(0, LrcParser.findActiveLineIndex(lines, 5_000L))
        assertEquals(0, LrcParser.findActiveLineIndex(lines, 9_999L))
        assertEquals(2, LrcParser.findActiveLineIndex(lines, 10_000L))
        assertEquals(2, LrcParser.findActiveLineIndex(lines, 19_999L))
        assertEquals(3, LrcParser.findActiveLineIndex(lines, 20_000L))
        assertEquals(3, LrcParser.findActiveLineIndex(lines, 999_000L))
    }

    @Test
    fun detectsRtlLtrAndDominantDirections() {
        assertEquals(LyricDirection.RTL, LrcParser.detectLineDirection("يا رايح وين مسافر؟"))
        assertEquals(LyricDirection.RTL, LrcParser.detectLineDirection("  123! \u064Eسلام hello"))
        assertEquals(LyricDirection.LTR, LrcParser.detectLineDirection("C'est la vie سلام"))
        assertEquals(LyricDirection.LTR, LrcParser.detectLineDirection("3ach9i fi bladi"))
        assertEquals(LyricDirection.NEUTRAL, LrcParser.detectLineDirection("... 2026 !!!"))

        val mostlyArabic = listOf("سطر أول", "سطر ثاني", "French line")
        assertEquals(LyricDirection.RTL, LrcParser.detectDominantDirection(mostlyArabic))

        val mostlyLatin = listOf("Line one", "Line two", "سطر عربي")
        assertEquals(LyricDirection.LTR, LrcParser.detectDominantDirection(mostlyLatin))

        val tied = listOf("سطر عربي", "Latin line", "...")
        assertEquals(LyricDirection.NEUTRAL, LrcParser.detectDominantDirection(tied))
    }
}
