package net.exyz.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteProjectionTest {
    @Test
    fun fitProjectionCentersLetterboxedImageAndClampsRectangles() {
        val notes = listOf(
            Note(2, 1, 900, 900, 200, 200, true, "bottom"),
            Note(1, 1, -10, -10, 50, 50, true, "top"),
            Note(3, 1, 0, 0, 0, 10, true, "degenerate"),
            Note(4, 1, 0, 0, 10, 10, false, "inactive"),
        )
        val projected = projectNotes(1000, 1000, 2000f, 1000f, notes)
        assertEquals(listOf(1L, 2L), projected.map { it.note.id })
        assertEquals(500f, projected[0].rect.left, 0.001f)
        assertEquals(0f, projected[0].rect.top, 0.001f)
        assertEquals(40f, projected[0].rect.width, 0.001f)
        assertEquals(40f, projected[0].rect.height, 0.001f)
        assertTrue(projected[0].hitRect.width >= 48f)
    }

    @Test
    fun zoomAndPanTransformTheSameFittedCoordinates() {
        val note = Note(7, 1, 100, 100, 200, 200, true, "text")
        val base = projectNotes(1000, 1000, 1000f, 1000f, listOf(note)).single().rect
        val transformed = projectNotes(1000, 1000, 1000f, 1000f, listOf(note), scale = 2f, offsetX = 10f, offsetY = -5f).single().rect
        assertEquals(2f * (base.left - 500f) + 500f + 10f, transformed.left, 0.001f)
        assertEquals(2f * (base.top - 500f) + 500f - 5f, transformed.top, 0.001f)
    }

    @Test
    fun invalidPostDimensionsProduceNoProjection() {
        val note = Note(1, 1, 0, 0, 10, 10, true, "")
        assertTrue(projectNotes(0, 100, 100f, 100f, listOf(note)).isEmpty())
        assertTrue(projectNotes(100, -1, 100f, 100f, listOf(note)).isEmpty())
    }
}
