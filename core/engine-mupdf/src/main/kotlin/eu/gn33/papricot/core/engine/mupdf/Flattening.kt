// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.idOf
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.Rect
import java.math.RoundingMode

/**
 * Flattens annotations of one page into its content (docs/adr/0046-outline-stamps-flattening.md): each is drawn where
 * and as MuPDF draws it, its appearance placed by `pdf_annot_transform` ([AnnotationTransform]) after the page's own
 * content, and is then deleted, with its pop-up window.
 *
 * MuPDF's own flattening (`pdf_bake_document`) draws every annotation anew first, which loses how its app drew it (the
 * app's ink is drawn through its outline), and stretches a note's icon over its whole rectangle; so it is not used.
 *
 * Only what a reader sees is flattened: what is hidden, seen only when printing, or in optional content stays an
 * annotation. A flattened note takes its thread with it, replies drawn as they are, statuses deleted. Called under the
 * document lock; [flatten] inside a journal operation.
 */
internal class Flattening(
    private val document: PDFDocument,
    private val page: PDFPage,
    private val annotations: PageAnnotations,
) {
    /** How many annotations [flatten] would draw or delete, for [ids] or, if null, for every annotation. */
    fun count(ids: List<AnnotationId>?): Int = withChosen(ids) { it.size }

    /**
     * Flattens [ids] with their threads or, if null, every annotation, adding the areas that change to [areas]; an id
     * not on the page throws [IllegalArgumentException].
     */
    fun flatten(ids: List<AnnotationId>?, areas: MutableList<Rect>) {
        val _ = page.update()
        withChosen(ids) { chosen ->
            if (chosen.isEmpty()) return@withChosen
            writeAppearances(chosen)
            val drawing = StringBuilder()
            page.getObject().using { pageObject ->
                xobjectsOf(pageObject).using { xobjects ->
                    for (annotation in chosen) {
                        areas += listOfNotNull(annotations.coverOf(annotation))
                        if (isShown(annotation)) draw(annotation, xobjects, drawing)
                    }
                }
                if (drawing.isNotEmpty()) append(pageObject, drawing.toString())
            }
            for (annotation in chosen) page.deleteAnnotation(annotation)
        }
        val _ = page.update()
    }

    /**
     * Runs [block] with the annotations to flatten, in the file's order (later ones are drawn on top); every annotation
     * object is let go afterwards.
     */
    private fun <T> withChosen(ids: List<AnnotationId>?, block: (List<PDFAnnotation>) -> T): T {
        ids?.forEach { id -> annotations.withAnnotation(id) {} }
        val listed = page.annotations.orEmpty().toList()
        try {
            val reported = listed.filter { it.type !in AnnotationValues.UNREPORTED }
            val named = ids?.toSet()
            val direct = reported.filter { annotation ->
                isShown(annotation) && (named == null || idOf(annotation)?.let { it in named } == true)
            }
            val threads = direct.mapNotNull(::idOf).flatMap(annotations::repliesTo).toSet()
            val chosen = reported.filter { it in direct || idOf(it)?.let { id -> id in threads } == true }
            return block(chosen)
        } finally {
            listed.forEach { it.destroy() }
        }
    }

    /**
     * Has MuPDF write an appearance into the file for each of [chosen] a reader sees that has none there. What it draws
     * for those outside an operation it keeps out of the file, where an operation does not see it.
     */
    private fun writeAppearances(chosen: List<PDFAnnotation>) {
        val missing = chosen.filter { annotation ->
            isShown(annotation) && annotation.getObject().using { appearanceOf(it)?.using { false } ?: true }
        }
        if (missing.isEmpty()) return
        missing.forEach { it.requestSynthesis() }
        val _ = page.update()
    }

    /** Whether a reader sees [annotation] on screen, as `pdf_process_annot` decides with the usage "View". */
    private fun isShown(annotation: PDFAnnotation): Boolean {
        if (annotation.flags and HIDING_FLAGS != 0) return false
        return annotation.getObject().using { dictionary -> dictionary.get(OPTIONAL_CONTENT).using { it.isNull } }
    }

    /** Draws [annotation]'s appearance, if it has one, into [drawing], naming it in [xobjects]. */
    private fun draw(annotation: PDFAnnotation, xobjects: PDFObject, drawing: StringBuilder) {
        annotation.getObject().using { dictionary ->
            appearanceOf(dictionary)?.using { appearance ->
                val rect = PdfBox.of(dictionary.get(RECT).using { it.numbers() }) ?: return
                val bbox = PdfBox.of(appearance.get(BBOX).using { it.numbers() }) ?: return
                val matrix = AnnotationTransform.of(
                    rect = rect,
                    bbox = bbox,
                    formMatrix = PdfMatrix.of(appearance.get(MATRIX).using { it.numbers() }) ?: PdfMatrix.IDENTITY,
                    flags = annotation.flags,
                    pageRotation = page.getObject().using { it.getInheritable(ROTATE).using { r -> if (r.isNumber) r.asInteger() else 0 } },
                )
                appearance.put(TYPE, document.newName(XOBJECT))
                appearance.put(SUBTYPE, document.newName(FORM))
                val name = freeName(xobjects, NAME_PREFIX + (dictionary.takeIf { it.isIndirect }?.asIndirect() ?: 0))
                xobjects.put(name, appearance)
                drawing.append("q\n")
                matrix.values.forEach { drawing.append(number(it)).append(' ') }
                drawing.append("cm\n/").append(name).append(" Do\nQ\n")
            }
        }
    }

    /** The normal appearance stream of [dictionary], an annotation's: `/AP /N`, or in it the one of its state `/AS`. */
    private fun appearanceOf(dictionary: PDFObject): PDFObject? {
        val normal = dictionary.get(APPEARANCES).using { it.get(NORMAL) }
        if (normal.isStream) return normal
        val state = dictionary.get(STATE).using { if (it.isName) it.asName() else null }
        val chosen = normal.using { if (state != null && it.isDictionary) it.get(state) else null }
        return chosen?.takeIf { it.isStream } ?: chosen?.destroy().let { null }
    }

    /** The page's `/XObject` resources, made if missing; inherited resources are given to the page first, as MuPDF does. */
    private fun xobjectsOf(pageObject: PDFObject): PDFObject {
        val own = pageObject.get(RESOURCES)
        val resources = if (!own.isNull) {
            own
        } else {
            own.destroy()
            val inherited = pageObject.getInheritable(RESOURCES)
            val found = if (inherited.isNull) inherited.using { document.newDictionary() } else inherited
            pageObject.put(RESOURCES, found)
            found
        }
        return resources.using { held ->
            val existing = held.get(XOBJECT)
            if (existing.isDictionary) {
                existing
            } else {
                existing.destroy()
                document.newDictionary().also { held.put(XOBJECT, it) }
            }
        }
    }

    /**
     * Adds [drawing] after the page's content, with as many `q` before that content and `Q` after it as bring the
     * graphics state back to how the page starts ([ContentBalance]), and one pair more around it all, as content often
     * changes the state outside any `q` (a `cm` that turns the page upside down, a color), which the balance does not see.
     */
    private fun append(pageObject: PDFObject, drawing: String) {
        val streams = pageObject.get(CONTENTS).using { contents ->
            when {
                contents.isArray -> (0 until contents.size()).map { contents.get(it) }
                contents.isStream -> listOf(pageObject.get(CONTENTS))
                else -> emptyList()
            }
        }
        try {
            var bytes = ByteArray(0)
            for (stream in streams) if (stream.isStream) bytes += stream.readStream() + NEWLINE
            val balance = ContentBalance.of(bytes)
            document.newArray().using { array ->
                document.addStream("q\n".repeat(balance.unopened + 1)).using(array::append)
                streams.forEach(array::append)
                document.addStream("Q\n".repeat(balance.unclosed + 1) + drawing).using(array::append)
                pageObject.put(CONTENTS, array)
            }
        } finally {
            streams.forEach { it.destroy() }
        }
    }

    private fun freeName(dictionary: PDFObject, wanted: String): String {
        var name = wanted
        var suffix = 1
        while (dictionary.get(name).using { !it.isNull }) name = "$wanted.${suffix++}"
        return name
    }

    private companion object {
        const val HIDING_FLAGS = PDFAnnotation.IS_INVISIBLE or PDFAnnotation.IS_HIDDEN or PDFAnnotation.IS_NO_VIEW
        const val APPEARANCES = "AP"
        const val NORMAL = "N"
        const val STATE = "AS"
        const val RECT = "Rect"
        const val BBOX = "BBox"
        const val MATRIX = "Matrix"
        const val ROTATE = "Rotate"
        const val TYPE = "Type"
        const val SUBTYPE = "Subtype"
        const val XOBJECT = "XObject"
        const val FORM = "Form"
        const val RESOURCES = "Resources"
        const val CONTENTS = "Contents"
        const val OPTIONAL_CONTENT = "OC"
        const val NAME_PREFIX = "Flattened"
        const val DECIMALS = 6
        val NEWLINE = byteArrayOf('\n'.code.toByte())

        /** [value] as PDF writes a number: at most six decimals, never in exponent form. */
        fun number(value: Float): String {
            if (value == 0f || !value.isFinite()) return "0"
            return value.toBigDecimal().setScale(DECIMALS, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
    }
}
