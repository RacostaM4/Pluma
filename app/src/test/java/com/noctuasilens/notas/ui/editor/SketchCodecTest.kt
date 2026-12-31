package com.noctuasilens.notas.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SketchCodecTest {

    @Test
    fun `encode and decode round-trips valid strokes`() {
        val strokes = listOf(
            SketchStroke(
                colorArgb = 0xFF10B981,
                baseWidth = 6f,
                points = listOf(
                    SketchPoint(0.1f, 0.2f, 0.5f),
                    SketchPoint(0.3f, 0.4f, 0.8f)
                )
            )
        )
        val encoded = SketchCodec.encode(strokes)
        assertNotNull(encoded)
        val decoded = SketchCodec.decode(encoded)
        assertEquals(strokes, decoded)
    }

    @Test
    fun `decode accepts exact MAX_STROKES boundary`() {
        val strokes = List(SketchCodec.MAX_STROKES) { idx ->
            SketchStroke(
                colorArgb = 0xFFF8FAFC,
                baseWidth = 3f,
                points = listOf(SketchPoint((idx % 100) / 100f, 0.5f))
            )
        }
        val encoded = SketchCodec.encode(strokes)
        val decoded = SketchCodec.decode(encoded)
        assertEquals(SketchCodec.MAX_STROKES, decoded.size)
    }

    @Test
    fun `decode rejects payloads exceeding MAX_STROKES`() {
        val strokes = List(SketchCodec.MAX_STROKES + 1) {
            SketchStroke(
                colorArgb = 0xFFF8FAFC,
                baseWidth = 3f,
                points = listOf(SketchPoint(0.5f, 0.5f))
            )
        }
        val encoded = SketchCodec.encode(strokes)
        val decoded = SketchCodec.decode(encoded)
        assertTrue("Expected empty list when stroke count exceeds MAX_STROKES", decoded.isEmpty())
    }

    @Test
    fun `decode accepts exact MAX_TOTAL_POINTS boundary`() {
        val strokesCount = 200
        val pointsPerStroke = SketchCodec.MAX_TOTAL_POINTS / strokesCount
        val strokes = List(strokesCount) {
            SketchStroke(
                colorArgb = 0xFFF8FAFC,
                baseWidth = 3f,
                points = List(pointsPerStroke) { p -> SketchPoint(p / 100f, 0.25f) }
            )
        }
        val encoded = SketchCodec.encode(strokes)
        val decoded = SketchCodec.decode(encoded)
        assertEquals(strokesCount, decoded.size)
    }

    @Test
    fun `decode rejects payloads exceeding MAX_TOTAL_POINTS`() {
        val strokesCount = 201
        val pointsPerStroke = 100 // 20_100 total > 20_000
        val strokes = List(strokesCount) {
            SketchStroke(
                colorArgb = 0xFFF8FAFC,
                baseWidth = 3f,
                points = List(pointsPerStroke) { p -> SketchPoint(p / 100f, 0.25f) }
            )
        }
        val encoded = SketchCodec.encode(strokes)
        val decoded = SketchCodec.decode(encoded)
        assertTrue("Expected empty list when total points exceed MAX_TOTAL_POINTS", decoded.isEmpty())
    }
}
