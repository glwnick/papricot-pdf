// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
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
    private const val FLOATS_PER_POINT = 2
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
        created = NO_DATE
        modified = NO_DATE
    }

    /** What [parcel] costs in a reply. */
    fun bytesOf(parcel: AnnotationParcel): Long = PARCEL_BYTES +
        ((parcel.text?.length ?: 0) + (parcel.author?.length ?: 0)).toLong() * Char.SIZE_BYTES +
        listOf(parcel.quads, parcel.ink, parcel.vertices, parcel.line).sumOf { (it?.size ?: 0).toLong() } * Float.SIZE_BYTES +
        (parcel.inkSizes?.size ?: 0).toLong() * Int.SIZE_BYTES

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
        val inkSizes = parcel.inkSizes ?: IntArray(0)
        val inkPoints = decodePoints(parcel.ink ?: FloatArray(0))
        require(inkSizes.all { it >= 0 } && inkSizes.sumOf { it.toLong() } == inkPoints.size.toLong()) { "Ink of the wrong shape" }
        val ink = buildList {
            var at = 0
            for (size in inkSizes) {
                add(inkPoints.subList(at, at + size))
                at += size
            }
        }
        val line = parcel.line ?: FloatArray(0)
        require(line.isEmpty() || line.size == FLOATS_PER_LINE) { "A line of the wrong shape" }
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
            ink = ink,
            vertices = decodePoints(parcel.vertices ?: FloatArray(0)),
            line = decodePoints(line).takeIf { it.size == 2 }?.let { LineSegment(it[0], it[1]) },
        )
    }

    private fun encodePoints(points: List<Point>): FloatArray = points.flatMap { listOf(it.x, it.y) }.toFloatArray()

    private fun decodePoints(floats: FloatArray): List<Point> {
        require(floats.size % FLOATS_PER_POINT == 0 && floats.all { it.isFinite() }) { "Points of the wrong shape" }
        return floats.toList().chunked(FLOATS_PER_POINT) { (x, y) -> Point(x, y) }
    }

    /** A box from its sides; throws [IllegalArgumentException] for one that is not finite or is inverted. */
    fun boxOf(left: Float, top: Float, right: Float, bottom: Float): Rect {
        require(listOf(left, top, right, bottom).all { it.isFinite() } && left <= right && top <= bottom) { "Not a box" }
        return Rect(left, top, right, bottom)
    }

    private fun colorOf(value: Int): Int? = value.takeIf { it != NONE }

    private fun instantOf(milliseconds: Long): Instant? = milliseconds.takeIf { it != NO_DATE }?.let(Instant::ofEpochMilli)
}
