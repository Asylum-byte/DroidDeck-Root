package com.droiddeck.launcher.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val first = editorReadingAnnotated(text, segments[0], match)
        assertEquals("abcd", first.text)
        assertEquals(1, first.spanStyles.size)
        assertEquals(2, first.spanStyles[0].start)
        assertEquals(4, first.spanStyles[0].end)
        assertEquals(EDITOR_HIGHLIGHT, first.spanStyles[0].item.background)
        val second = editorReadingAnnotated(text, segments[1], match)
        assertEquals("efgh", second.text)
        assertEquals(1, second.spanStyles.size)
        assertEquals(0, second.spanStyles[0].start)
        assertEquals(2, second.spanStyles[0].end)
        val third = editorReadingAnnotated(text, segments[2], match)
        assertEquals("ij", third.text)
        assertTrue(third.spanStyles.isEmpty())
        val plain = editorReadingAnnotated(text, segments[0], emptyList())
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
}
