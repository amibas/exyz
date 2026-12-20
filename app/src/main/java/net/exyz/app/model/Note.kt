package net.exyz.app.model

import kotlin.math.max
import kotlin.math.min

/** An active text rectangle in a Post's original-image pixel coordinates. */
data class Note(
    val id: Long,
    val postId: Long,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val isActive: Boolean,
    val body: String,
    val creatorName: String? = null,
)

val Post.supportsNotes: Boolean
    get() = hasNotes && video.isBlank() && videoSources.isEmpty()

data class NoteRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
}

data class ProjectedNote(
    val note: Note,
    val rect: NoteRect,
    val hitRect: NoteRect,
)

/**
 * Maps active notes from original pixels into a ContentScale.Fit viewport. The optional scale
 * and offset are applied around the viewport center, matching the image viewer transform.
 */
fun projectNotes(
    postWidth: Int,
    postHeight: Int,
    viewportWidth: Float,
    viewportHeight: Float,
    notes: List<Note>,
    scale: Float = 1f,
    offsetX: Float = 0f,
    offsetY: Float = 0f,
    minimumTouchTarget: Float = 48f,
): List<ProjectedNote> {
    if (postWidth <= 0 || postHeight <= 0 || viewportWidth <= 0f || viewportHeight <= 0f) return emptyList()
    val fit = min(viewportWidth / postWidth, viewportHeight / postHeight)
    if (!fit.isFinite() || fit <= 0f) return emptyList()
    val imageWidth = postWidth * fit
    val imageHeight = postHeight * fit
    val originX = (viewportWidth - imageWidth) / 2f
    val originY = (viewportHeight - imageHeight) / 2f
    val zoom = scale.coerceAtLeast(0.01f)
    val centerX = viewportWidth / 2f
    val centerY = viewportHeight / 2f
    fun transform(value: Float, center: Float, offset: Float): Float = center + (value - center) * zoom + offset
    return notes.asSequence()
        .filter { it.isActive && it.width > 0 && it.height > 0 }
        .mapNotNull { note ->
            val left = note.x.coerceIn(0, postWidth).toFloat()
            val top = note.y.coerceIn(0, postHeight).toFloat()
            val right = (note.x.toLong() + note.width).coerceIn(0L, postWidth.toLong()).toFloat()
            val bottom = (note.y.toLong() + note.height).coerceIn(0L, postHeight.toLong()).toFloat()
            if (right <= left || bottom <= top) return@mapNotNull null
            val raw = NoteRect(
                transform(originX + left * fit, centerX, offsetX),
                transform(originY + top * fit, centerY, offsetY),
                transform(originX + right * fit, centerX, offsetX),
                transform(originY + bottom * fit, centerY, offsetY),
            )
            val visual = NoteRect(
                min(raw.left, raw.right), min(raw.top, raw.bottom),
                max(raw.left, raw.right), max(raw.top, raw.bottom),
            )
            val extraX = ((minimumTouchTarget - visual.width).coerceAtLeast(0f)) / 2f
            val extraY = ((minimumTouchTarget - visual.height).coerceAtLeast(0f)) / 2f
            ProjectedNote(
                note,
                visual,
                NoteRect(visual.left - extraX, visual.top - extraY, visual.right + extraX, visual.bottom + extraY),
            )
        }
        .sortedWith(compareBy<ProjectedNote> { it.rect.top }.thenBy { it.rect.left }.thenBy { it.note.id })
        .toList()
}

fun normalizeNotes(postWidth: Int, postHeight: Int, notes: List<Note>): List<Note> {
    if (postWidth <= 0 || postHeight <= 0) return emptyList()
    return notes.asSequence()
        .filter { it.isActive && it.width > 0 && it.height > 0 }
        .mapNotNull { note ->
            val left = note.x.coerceIn(0, postWidth)
            val top = note.y.coerceIn(0, postHeight)
            val right = (note.x.toLong() + note.width).coerceIn(0L, postWidth.toLong()).toInt()
            val bottom = (note.y.toLong() + note.height).coerceIn(0L, postHeight.toLong()).toInt()
            if (right <= left || bottom <= top) null else note.copy(
                x = left, y = top, width = right - left, height = bottom - top,
            )
        }
        .sortedWith(compareBy<Note> { it.y }.thenBy { it.x }.thenBy { it.id })
        .toList()
}
