// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import java.time.Instant

/**
 * Annotations as they cross binder (AnnotationParcel).
 * Decoding checks everything, since each side takes the other's word for nothing: a parcel of the wrong shape throws
 * [IllegalArgumentException].
 */
internal object AnnotationParcels {
    private const val NONE = -1
    private const val NO_ID = 0
    private const val NO_DATE = Long.MIN_VALUE
    private const val FLOATS_PER_LINE = 4

    /** Bytes of a parcel besides its texts and points: its numbers, and the sizes binder writes for its arrays. */
    const val PARCEL_BYTES = 160L

    fun encode(annotation: Annotation): AnnotationParcel = encode(annotation.content).apply {
        id = annotation.id.value
        created = annotation.created?.toEpochMilli() ?: NO_DATE
        modified = annotation.modified?.toEpochMilli() ?: NO_DATE
    }

    fun encode(content: AnnotationContent): AnnotationParcel = AnnotationParcel().apply {
        id = NO_ID
        kind = content.kind.ordinal
        left = content.bounds.left
        top = content.bounds.top
        right = content.bounds.right
        bottom = content.bounds.bottom
        color = content.color ?: NONE
        interiorColor = content.interiorColor ?: NONE
        opacity = content.opacity
        borderWidth = content.borderWidth
        text = content.text
        author = content.author
        inReplyTo = content.inReplyTo?.value ?: NO_ID
        quads = EngineProtocol.encodeQuads(content.quads)
        inkSizes = content.ink.map { it.size }.toIntArray()
        ink = encodePoints(content.ink.flatten())
        vertices = encodePoints(content.vertices)
        line = content.line?.let { floatArrayOf(it.start.x, it.start.y, it.end.x, it.end.y) } ?: FloatArray(0)
        lineStart = content.lineStart.ordinal
        lineEnd = content.lineEnd.ordinal
        cloudiness = content.cloudiness
        outlineSizes = content.outline.map { it.size }.toIntArray()
        outline = encodePoints(content.outline.flatten())
        fontSize = content.fontSize
        callout = encodePoints(listOfNotNull(content.callout))
        icon = content.icon.ordinal
        state = content.state?.ordinal ?: NONE
        content.textStyle?.let { style ->
            font = style.font.key
            bold = style.bold
            italic = style.italic
            alignment = style.alignment.ordinal
        }
        created = NO_DATE
        modified = NO_DATE
    }

    /** What [parcel] costs in a reply. */
    fun bytesOf(parcel: AnnotationParcel): Long = PARCEL_BYTES +
        listOf(parcel.text, parcel.author, parcel.font).sumOf { it?.length ?: 0 }.toLong() * Char.SIZE_BYTES +
        listOf(parcel.quads, parcel.ink, parcel.vertices, parcel.line, parcel.outline, parcel.callout).sumOf { (it?.size ?: 0).toLong() } *
        Float.SIZE_BYTES +
        ((parcel.inkSizes?.size ?: 0) + (parcel.outlineSizes?.size ?: 0)).toLong() * Int.SIZE_BYTES

    fun decodeAnnotation(parcel: AnnotationParcel): Annotation = Annotation(
        id = AnnotationId(parcel.id),
        content = decodeContent(parcel),
        created = instantOf(parcel.created),
        modified = instantOf(parcel.modified),
    )

    fun decodeContent(parcel: AnnotationParcel): AnnotationContent {
        val kind = requireNotNull(AnnotationKind.entries.getOrNull(parcel.kind)) { "Unknown kind of annotation: ${parcel.kind}" }
        val quads = parcel.quads ?: FloatArray(0)
        require(quads.size % EngineProtocol.FLOATS_PER_QUAD == 0 && quads.all { it.isFinite() }) { "Quads of the wrong shape" }
        val line = parcel.line ?: FloatArray(0)
        require(line.isEmpty() || line.size == FLOATS_PER_LINE) { "A line of the wrong shape" }
        val callout = decodePoints(parcel.callout ?: FloatArray(0))
        require(callout.size <= 1) { "A callout of the wrong shape" }
        return AnnotationContent(
            kind = kind,
            bounds = boxOf(parcel.left, parcel.top, parcel.right, parcel.bottom),
            color = colorOf(parcel.color),
            interiorColor = colorOf(parcel.interiorColor),
            opacity = parcel.opacity,
            borderWidth = parcel.borderWidth,
            text = parcel.text.orEmpty(),
            author = parcel.author.orEmpty(),
            inReplyTo = parcel.inReplyTo.takeIf { it != NO_ID }?.let(::AnnotationId),
            quads = EngineProtocol.decodeQuads(quads),
            ink = decodeLines(parcel.inkSizes, parcel.ink),
            vertices = decodePoints(parcel.vertices ?: FloatArray(0)),
            line = decodePoints(line).takeIf { it.size == 2 }?.let { LineSegment(it[0], it[1]) },
            lineStart = endingOf(parcel.lineStart),
            lineEnd = endingOf(parcel.lineEnd),
            cloudiness = parcel.cloudiness,
            outline = decodeLines(parcel.outlineSizes, parcel.outline),
            fontSize = parcel.fontSize,
            callout = callout.firstOrNull(),
            icon = requireNotNull(NoteIcon.entries.getOrNull(parcel.icon)) { "Unknown note icon: ${parcel.icon}" },
            state = parcel.state.takeIf { it != NONE }?.let { state ->
                requireNotNull(NoteState.entries.getOrNull(state)) { "Unknown note status: $state" }
            },
            textStyle = parcel.font?.let { styleOf(it, parcel) },
        )
    }

    /** A box from its sides; throws [IllegalArgumentException] for one that is not finite or is inverted. */
    fun boxOf(left: Float, top: Float, right: Float, bottom: Float): Rect {
        require(listOf(left, top, right, bottom).all { it.isFinite() } && left <= right && top <= bottom) { "Not a box" }
        return Rect(left, top, right, bottom)
    }

    private fun colorOf(value: Int): Int? = value.takeIf { it != NONE }

    private fun endingOf(ordinal: Int): LineEnding =
        requireNotNull(LineEnding.entries.getOrNull(ordinal)) { "Unknown line ending: $ordinal" }

    private fun styleOf(font: String, parcel: AnnotationParcel) = PageTextStyle(
        font = requireNotNull(PageFont.of(font)) { "Unknown font" },
        bold = parcel.bold,
        italic = parcel.italic,
        alignment = requireNotNull(TextAlignment.entries.getOrNull(parcel.alignment)) { "Unknown alignment: ${parcel.alignment}" },
    )

    private fun instantOf(milliseconds: Long): Instant? = milliseconds.takeIf { it != NO_DATE }?.let(Instant::ofEpochMilli)
}

/** Lines of points, [sizes] points each, from [floats]. */
private fun decodeLines(sizes: IntArray?, floats: FloatArray?): List<List<Point>> {
    val counts = sizes ?: IntArray(0)
    val points = decodePoints(floats ?: FloatArray(0))
    require(counts.all { it >= 0 } && counts.sumOf { it.toLong() } == points.size.toLong()) { "Lines of the wrong shape" }
    return buildList {
        var at = 0
        for (count in counts) {
            add(points.subList(at, at + count))
            at += count
        }
    }
}

private fun encodePoints(points: List<Point>): FloatArray = points.flatMap { listOf(it.x, it.y) }.toFloatArray()

private fun decodePoints(floats: FloatArray): List<Point> {
    require(floats.size % FLOATS_PER_POINT == 0 && floats.all { it.isFinite() }) { "Points of the wrong shape" }
    return floats.toList().chunked(FLOATS_PER_POINT) { (x, y) -> Point(x, y) }
}

private const val FLOATS_PER_POINT = 2
