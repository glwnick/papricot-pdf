// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.colorOf
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.idOf
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.instantOf
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.kindOf
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.rgbOf
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.Rect
import java.util.Date
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Reads and writes the annotations of one PDF page (ADR 0035), in page coordinates: MuPDF's own, moved so that the page's
 * top-left corner is (0, 0) ([origin] is the page's bounds in MuPDF's coordinates).
 *
 * An annotation's id is the number of its object in the file. Links, form fields and pop-up windows are not annotations
 * a reader makes, and an annotation written straight into the page's list without an object of its own cannot be named,
 * so neither is reported. Called under the document lock.
 */
internal class PageAnnotations(
    val page: PDFPage,
    private val origin: FitzRect = page.bounds,
    private val fonts: PageFonts = PageFonts(),
) {
    /**
     * The reported annotations, in the file's order, at most [limit]. One larger than [AnnotationContent.MAX_TEXT] or
     * [AnnotationContent.MAX_POINTS] allows is left out: no app makes one, and it could not pass between processes.
     */
    fun read(limit: Int): List<Annotation> {
        // MuPDF works out how annotations without an appearance of their own look, and with it the shape inside their
        // rectangle, when it loads or draws the page, but not after an undo: done here, reading never depends on that.
        val _ = page.update()
        return withAnnotations { annotations ->
            annotations.asSequence()
                .mapNotNull { annotation ->
                    val id = idOf(annotation) ?: return@mapNotNull null
                    val content = contentOf(annotation) ?: return@mapNotNull null
                    // What is hidden is not seen, except a note's status, which its thread shows.
                    if (Notes.isHidden(annotation) && content.state == null) return@mapNotNull null
                    Annotation(id, content, instantOf(annotation.creationDate), instantOf(annotation.modificationDate))
                }
                .take(limit)
                .toList()
        }
    }

    /** Runs [block] with the reported annotation [id], or throws [IllegalArgumentException] if there is none. */
    fun <T> withAnnotation(id: AnnotationId, block: (PDFAnnotation) -> T): T = withAnnotations { annotations ->
        val annotation = requireNotNull(annotations.firstOrNull { idOf(it) == id }) { "No annotation $id on this page" }
        block(annotation)
    }

    /** The text added to the page. */
    fun pageTexts(): List<AnnotationId> = withAnnotations { annotations ->
        annotations.filter { kindOf(it) == AnnotationKind.PageText }.mapNotNull(::idOf)
    }

    /** The annotations that answer [id], and those that answer them, and so on: its thread, without it. */
    fun repliesTo(id: AnnotationId): List<AnnotationId> = withAnnotations { annotations ->
        val replyTo = annotations.mapNotNull { annotation -> idOf(annotation)?.let { it to replyOf(annotation) } }
        val thread = linkedSetOf(id)
        var grown = true
        while (grown) {
            grown = false
            for ((reply, answered) in replyTo) if (answered in thread && thread.add(reply)) grown = true
        }
        thread.drop(1)
    }

    /** The area [annotation] covers on screen. */
    fun coverOf(annotation: PDFAnnotation): Rect? = annotation.bounds.toModelOrNull(origin)

    /**
     * Makes an annotation with [content] and returns its id and the area it covers. Called inside a journal operation.
     */
    fun add(document: PDFDocument, content: AnnotationContent, now: Date): Pair<AnnotationId, Rect?> {
        val annotation = page.createAnnotation(AnnotationValues.typeOf(content.kind))
        try {
            annotation.creationDate = now
            // What other programs leave where they apply the mark; without a color they leave nothing to be seen.
            if (content.kind == AnnotationKind.Redact) annotation.getObject().using { RedactionMark.blacken(document, it) }
            write(document, annotation, content, now)
            val id = checkNotNull(idOf(annotation)) { "A new annotation has no object of its own" }
            return id to coverOf(annotation)
        } finally {
            annotation.destroy()
        }
    }

    /**
     * Gives [annotation] [content], whose kind is its own, and draws it again, ink with an outline as that outline
     * ([InkAppearance]), a text box fitted to its text unless not [fitted]. Called inside a journal operation.
     */
    fun write(document: PDFDocument, annotation: PDFAnnotation, content: AnnotationContent, now: Date, fitted: Boolean = true) {
        val kept = content.normalized()
        val textBox = kept.kind == AnnotationKind.FreeText
        // A text box's own color fills it; its text and lines take theirs from its default appearance (TextBoxes).
        annotation.color = colorOf(if (textBox) kept.interiorColor else kept.color)
        if (annotation.hasInteriorColor()) annotation.interiorColor = colorOf(kept.interiorColor)
        annotation.opacity = kept.opacity
        if (annotation.hasBorder()) annotation.borderWidth = kept.borderWidth
        annotation.contents = kept.text
        if (annotation.hasAuthor()) annotation.author = kept.author
        replyTo(document, annotation, kept.inReplyTo)
        if (textBox) {
            TextBoxes.write(annotation, kept, origin, fitted)
        } else if (kept.kind == AnnotationKind.PageText) {
            PageTexts(document, origin, fonts).write(annotation, kept, fitted)
        } else {
            writeShape(annotation, kept)
            writeLook(annotation, kept)
            if (kept.kind == AnnotationKind.Text) Notes.write(page, annotation, kept, origin)
        }
        annotation.modificationDate = now
        val _ = annotation.update()
        if (kept.kind == AnnotationKind.Ink && content.outline.isNotEmpty()) {
            InkAppearance.write(document, page, origin, annotation, content)
        }
        val _ = page.update()
    }

    private fun writeShape(annotation: PDFAnnotation, content: AnnotationContent) {
        when {
            annotation.hasQuadPoints() -> annotation.quadPoints = content.quads.map { it.toFitz(origin) }.toTypedArray()
            annotation.hasInkList() ->
                annotation.inkList = content.ink.map { stroke -> stroke.map { it.toFitz(origin) }.toTypedArray() }.toTypedArray()
            annotation.hasVertices() -> annotation.vertices = content.vertices.map { it.toFitz(origin) }.toTypedArray()
            annotation.hasLine() -> content.line?.let { annotation.setLine(it.start.toFitz(origin), it.end.toFitz(origin)) }
            annotation.hasRect() -> {
                if (content.kind == AnnotationKind.Square || content.kind == AnnotationKind.Circle) {
                    annotation.keepBorderInside(content.borderWidth)
                }
                annotation.rect = content.bounds.toFitz(origin)
            }
        }
    }

    /** The ends of [annotation]'s line and its cloud, written only where they differ, so a plain shape gains no entries. */
    private fun writeLook(annotation: PDFAnnotation, content: AnnotationContent) {
        if (content.kind.hasLineEndings) {
            val styles = intArrayOf(AnnotationValues.styleOf(content.lineStart), AnnotationValues.styleOf(content.lineEnd))
            val now = if (annotation.hasLineEndingStyles()) annotation.lineEndingStyles else null
            if (!styles.contentEquals(now ?: intArrayOf(PDFAnnotation.LINE_ENDING_NONE, PDFAnnotation.LINE_ENDING_NONE))) {
                annotation.setLineEndingStyles(styles)
            }
        }
        if (content.kind.canBeCloudy && (content.cloudiness > 0f || annotation.borderEffect != PDFAnnotation.BORDER_EFFECT_NONE)) {
            val cloudy = content.cloudiness > 0f
            annotation.borderEffect = if (cloudy) PDFAnnotation.BORDER_EFFECT_CLOUDY else PDFAnnotation.BORDER_EFFECT_NONE
            annotation.borderEffectIntensity = content.cloudiness
        }
    }

    /** Runs [block] with the page's reported annotations, and destroys every annotation object afterwards. */
    private fun <T> withAnnotations(block: (List<PDFAnnotation>) -> T): T {
        val annotations = page.annotations.orEmpty().toList()
        try {
            return block(annotations.filter { it.type !in AnnotationValues.UNREPORTED })
        } finally {
            annotations.forEach { it.destroy() }
        }
    }

    /** What [annotation] shows and says; null if it is too large to report. */
    fun contentOf(annotation: PDFAnnotation): AnnotationContent? {
        val text = annotation.contents.orEmpty()
        val author = if (annotation.hasAuthor()) annotation.author.orEmpty() else ""
        if (text.length + author.length > AnnotationContent.MAX_TEXT || hasTooManyPoints(annotation)) return null
        val box = if (annotation.hasRect()) annotation.rect else annotation.bounds
        val borderWidth = if (annotation.hasBorder()) annotation.borderWidth else 0f
        val read = withShapeOf(
            annotation,
            AnnotationContent(
                kind = kindOf(annotation),
                bounds = box.toModelOrNull(origin) ?: Rect(0f, 0f, 0f, 0f),
                color = rgbOf(annotation.color),
                interiorColor = if (annotation.hasInteriorColor()) rgbOf(annotation.interiorColor) else null,
                opacity = opacityOf(annotation),
                borderWidth = borderWidth.takeIf { it.isFinite() && it >= 0f } ?: 0f,
                text = text,
                author = author,
                inReplyTo = replyOf(annotation),
            ),
        )
        return when (read.kind) {
            AnnotationKind.FreeText -> TextBoxes.read(annotation, read, origin)
            AnnotationKind.Text -> Notes.read(annotation, read)
            AnnotationKind.PageText -> PageTexts.read(annotation, read)
            else -> read
        }
    }

    /** [content] with the points [annotation] is drawn through, the ends of its line and its cloud. */
    private fun withShapeOf(annotation: PDFAnnotation, content: AnnotationContent): AnnotationContent =
        withPointsOf(annotation, content).run {
            val lines = kind.hasLineEndings && kind != AnnotationKind.FreeText
            val endings = if (lines && annotation.hasLineEndingStyles()) annotation.lineEndingStyles else null
            val cloudy = kind.canBeCloudy && annotation.borderEffect == PDFAnnotation.BORDER_EFFECT_CLOUDY
            copy(
                lineStart = endings?.getOrNull(0)?.let(AnnotationValues::endingOf) ?: LineEnding.None,
                lineEnd = endings?.getOrNull(1)?.let(AnnotationValues::endingOf) ?: LineEnding.None,
                cloudiness = if (cloudy) {
                    annotation.borderEffectIntensity.takeIf { it.isFinite() }
                        ?.coerceIn(0f, AnnotationContent.MAX_CLOUDINESS) ?: 0f
                } else {
                    0f
                },
            )
        }

    private fun withPointsOf(annotation: PDFAnnotation, content: AnnotationContent): AnnotationContent = when {
        annotation.hasQuadPoints() -> content.copy(quads = annotation.quadPoints.orEmpty().map { it.toModel(origin) })
        annotation.hasInkList() ->
            content.copy(ink = annotation.inkList.orEmpty().map { stroke -> stroke.orEmpty().map { it.toModel(origin) } })
        annotation.hasVertices() -> content.copy(vertices = annotation.vertices.orEmpty().map { it.toModel(origin) })
        annotation.hasLine() -> content.copy(
            line = annotation.line?.takeIf { it.size == 2 }?.let { LineSegment(it[0].toModel(origin), it[1].toModel(origin)) },
        )
        else -> content
    }
}

private fun replyTo(document: PDFDocument, annotation: PDFAnnotation, inReplyTo: AnnotationId?) {
    val dictionary = annotation.getObject()
    try {
        if (inReplyTo == null) {
            dictionary.delete(IN_REPLY_TO)
        } else {
            val target = document.newIndirect(inReplyTo.value, 0)
            try {
                dictionary.put(IN_REPLY_TO, target)
            } finally {
                target.destroy()
            }
        }
    } finally {
        dictionary.destroy()
    }
}

private fun replyOf(annotation: PDFAnnotation): AnnotationId? {
    val dictionary = annotation.getObject()
    try {
        val target = dictionary.get(IN_REPLY_TO)
        try {
            return if (target.isIndirect) target.asIndirect().takeIf { it > 0 }?.let(::AnnotationId) else null
        } finally {
            target.destroy()
        }
    } finally {
        dictionary.destroy()
    }
}

private fun hasTooManyPoints(annotation: PDFAnnotation) = AnnotationValues.pointCountOf(annotation) > AnnotationContent.MAX_POINTS

private fun opacityOf(annotation: PDFAnnotation) = annotation.opacity.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f

private const val IN_REPLY_TO = "IRT"
