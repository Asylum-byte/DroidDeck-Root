package com.droiddeck.launcher.files

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TextEditorReadingModeTest {

    @Test
    fun estimateCountsEachShortLineAsOneRow() {
        val height = editorEstimatedHeightPx(
            text = "a\nb\nc",
            textWidthPx = 100f,
            lineHeightPx = 10f,
            charWidthPx = 5f,
            wideCharWidthPx = 10f,
        )
        assertEquals(30f, height, 0.001f)
    }

    @Test
    fun estimateWrapsLongLinesByWord() {
        val text = "aaaaaaaaaaa aaaaaaaaaaa aaaaaaaaaaa"
        val height = editorEstimatedHeightPx(
            text = text,
            textWidthPx = 100f,
            lineHeightPx = 10f,
            charWidthPx = 5f,
            wideCharWidthPx = 10f,
        )
        assertEquals(30f, height, 0.001f)
    }

    @Test
    fun estimateChargesWideCodePointsDoubleWidth() {
        val height = editorEstimatedHeightPx(
            text = "好".repeat(11),
            textWidthPx = 100f,
            lineHeightPx = 10f,
            charWidthPx = 5f,
            wideCharWidthPx = 10f,
        )
        assertEquals(20f, height, 0.001f)
    }

    @Test
    fun estimateRefusesWhenWidthIsUnknown() {
        val height = editorEstimatedHeightPx("hi", 0f, 10f, 5f, 10f)
        assertEquals(Float.MAX_VALUE, height, 0f)
    }

    @Test
    fun estimateGrowsPastTheReadingThreshold() {
        val tall = buildString {
            repeat(6000) { append("line ").append(it).append('\n') }
        }
        val over = editorEstimatedHeightPx(tall, 1000f, 50f, 10f, 20f)
        assertTrue(over > EDITOR_READING_MODE_MAX_HEIGHT_PX)
        val small = editorEstimatedHeightPx("hi", 1000f, 50f, 10f, 20f)
        assertTrue(small <= EDITOR_READING_MODE_MAX_HEIGHT_PX)
    }

    @Test
    fun segmentsSplitLongLinesAndKeepLineNumbers() {
        val segments = editorReadingSegments("x".repeat(25), maxSegmentChars = 10)
        assertEquals(3, segments.size)
        assertEquals(EditorReadingSegment(0, 0, 10), segments[0])
        assertEquals(EditorReadingSegment(0, 10, 20), segments[1])
        assertEquals(EditorReadingSegment(0, 20, 25), segments[2])
    }

    @Test
    fun segmentsCoverEmptyLines() {
        val segments = editorReadingSegments("abc\n\nde")
        assertEquals(
            listOf(
                EditorReadingSegment(0, 0, 3),
                EditorReadingSegment(1, 4, 4),
                EditorReadingSegment(2, 5, 7),
            ),
            segments,
        )
    }

    @Test
    fun offsetResolvesToItsSegment() {
        val segments = editorReadingSegments("hello\nworld!")
        assertEquals(0, editorSegmentIndexForOffset(segments, 0))
        assertEquals(0, editorSegmentIndexForOffset(segments, 4))
        assertEquals(0, editorSegmentIndexForOffset(segments, 5))
        assertEquals(1, editorSegmentIndexForOffset(segments, 6))
        assertEquals(1, editorSegmentIndexForOffset(segments, 12))
        val chunked = editorReadingSegments("y".repeat(25), maxSegmentChars = 10)
        assertEquals(0, editorSegmentIndexForOffset(chunked, 9))
        assertEquals(1, editorSegmentIndexForOffset(chunked, 10))
        assertEquals(2, editorSegmentIndexForOffset(chunked, 20))
    }

    @Test
    fun matchHighlightSlicesAcrossSegments() {
        val text = "abcdefghij"
        val segments = editorReadingSegments(text, maxSegmentChars = 4)
        assertEquals(3, segments.size)
        val match = listOf(2 until 6)
        val first = editorReadingAnnotated(text, segments, 0, match)
        assertEquals("abcd", first.text)
        assertEquals(1, first.spanStyles.size)
        assertEquals(2, first.spanStyles[0].start)
        assertEquals(4, first.spanStyles[0].end)
        assertEquals(EDITOR_HIGHLIGHT, first.spanStyles[0].item.background)
        val second = editorReadingAnnotated(text, segments, 1, match)
        assertEquals("efgh", second.text)
        assertEquals(1, second.spanStyles.size)
        assertEquals(0, second.spanStyles[0].start)
        assertEquals(2, second.spanStyles[0].end)
        val third = editorReadingAnnotated(text, segments, 2, match)
        assertEquals("ij", third.text)
        assertTrue(third.spanStyles.isEmpty())
        val plain = editorReadingAnnotated(text, segments, 0, emptyList())
        assertTrue(plain.spanStyles.isEmpty())
    }

    @Test
    fun estimateCountsCarriageReturnLinesAsSeparateRows() {
        val height = editorEstimatedHeightPx(
            text = "a\rb\rc",
            textWidthPx = 100f,
            lineHeightPx = 10f,
            charWidthPx = 5f,
            wideCharWidthPx = 10f,
        )
        assertEquals(30f, height, 0.001f)
        val crlf = editorEstimatedHeightPx(
            text = "a\r\nb",
            textWidthPx = 100f,
            lineHeightPx = 10f,
            charWidthPx = 5f,
            wideCharWidthPx = 10f,
        )
        assertEquals(20f, crlf, 0.001f)
    }

    @Test
    fun estimateChargesAStraddlingSpaceRunAsANewRow() {
        val height = editorEstimatedHeightPx(
            text = "a".repeat(18) + "   " + "bb",
            textWidthPx = 100f,
            lineHeightPx = 10f,
            charWidthPx = 5f,
            wideCharWidthPx = 10f,
        )
        assertEquals(20f, height, 0.001f)
    }

    @Test
    fun segmentsSplitCarriageReturnLines() {
        assertEquals(
            listOf(
                EditorReadingSegment(0, 0, 1),
                EditorReadingSegment(1, 2, 3),
                EditorReadingSegment(2, 4, 5),
            ),
            editorReadingSegments("a\rb\rc"),
        )
    }

    @Test
    fun segmentsLeaveOutBothCharactersOfACrlfBreak() {
        val line = "a".repeat(8_000)
        assertEquals(
            listOf(
                EditorReadingSegment(0, 0, 8_000),
                EditorReadingSegment(1, 8_002, 8_003),
                EditorReadingSegment(2, 8_005, 8_005),
                EditorReadingSegment(3, 8_007, 8_007),
            ),
            editorReadingSegments(line + "\r\nb\r\n\r\n"),
        )
    }

    @Test
    fun segmentsDoNotSplitSurrogatePairs() {
        val text = "a".repeat(7_999) + "😀" + "b".repeat(10)
        val segments = editorReadingSegments(text)
        assertEquals(2, segments.size)
        assertEquals(EditorReadingSegment(0, 0, 7_999), segments[0])
        assertEquals(EditorReadingSegment(0, 7_999, 8_011), segments[1])
    }

    @Test
    fun segmentsKeepWholeCharactersTogether() {
        for (character in listOf("e\u0301", "\uD83C\uDDFA\uD83C\uDDF8", "\uD83D\uDC69\u200D\uD83D\uDCBB")) {
            val text = "a".repeat(8_000 - character.length + 1) + character + "b".repeat(10)
            val segments = editorReadingSegments(text)
            assertEquals(character, 8_001 - character.length, segments[0].end)
            assertEquals(text, segments.joinToString("") { text.substring(it.start, it.end) })
        }
    }

    @Test
    fun segmentsAdvanceThroughACharacterLongerThanTheCap() {
        val text = "e" + "\u0301".repeat(200)
        val segments = editorReadingSegments(text, maxSegmentChars = 10)
        assertEquals(text, segments.joinToString("") { text.substring(it.start, it.end) })
        assertTrue(segments.all { it.end > it.start })
    }

    @Test
    fun estimateCoversRowsThatBreakAfterAHyphen() {
        val height = editorEstimatedHeightPx(("a".repeat(18) + "-").repeat(16_000), 200f, 18f, 8.45f, 14.95f)
        assertTrue(height >= 16_000 * 18f)
        assertEquals(20f, editorEstimatedHeightPx("a".repeat(40), 100f, 10f, 5f, 10f), 0.001f)
    }

    private fun copied(text: String, segments: List<EditorReadingSegment>, rows: IntRange, from: Int, to: Int): AnnotatedString =
        buildAnnotatedString {
            for (index in rows) {
                val row = editorReadingAnnotated(text, segments, index, emptyList())
                val start = if (index == rows.first) from else 0
                val end = if (index == rows.last) to else row.length
                if (end > start) append(row.subSequence(start, end))
            }
        }

    @Test
    fun copiedRowsKeepTheBreaksOfTheFile() {
        val text = "one\ntwo\r\n\r\nfour\n"
        val segments = editorReadingSegments(text)
        assertEquals("ne\ntwo\r\n\r\nfo", editorReadingCopied(copied(text, segments, 0..3, 1, 2), text, segments))
        assertEquals("wo", editorReadingCopied(copied(text, segments, 1..1, 1, 3), text, segments))
    }

    @Test
    fun copiedPiecesOfOneLongLineStayOneLine() {
        val text = "a".repeat(8_000) + "b".repeat(10) + "\nc"
        val segments = editorReadingSegments(text)
        assertEquals(text, editorReadingCopied(copied(text, segments, 0..2, 0, 1), text, segments))
    }

    @Test
    fun estimateIgnoresTheCarriageReturnOfAWindowsLineEnding() {
        val line = "a".repeat(20)
        assertEquals(
            editorEstimatedHeightPx("$line\n$line", 100f, 10f, 5f, 10f),
            editorEstimatedHeightPx("$line\r\n$line", 100f, 10f, 5f, 10f),
            0.001f,
        )
    }
}
