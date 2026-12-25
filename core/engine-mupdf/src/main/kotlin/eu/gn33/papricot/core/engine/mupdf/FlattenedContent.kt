// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import java.math.RoundingMode

/**
 * Draws annotations and form fields into the content of [page] where and as MuPDF draws them
 * (docs/adr/0046-outline-stamps-flattening.md, docs/adr/0054-reset-flatten-xfa.md): the appearance of each placed by
 * `pdf_annot_transform` ([AnnotationTransform]) after the page's own content. Called under the document lock, inside a
 * journal operation but for [isShown].
 */
internal class FlattenedContent(private val document: PDFDocument, private val page: PDFPage) {
    /**
     * Has MuPDF write an appearance into the file for each of [chosen] a reader sees that has none there, or with
     * [anew] for all of them. What it draws for those outside an operation it keeps out of the file, where an operation does
     * not see it.
     */
    fun writeAppearances(chosen: List<PDFAnnotation>, anew: Boolean = false) {
        val missing = chosen.filter { annotation ->
            isShown(annotation) && (anew || annotation.getObject().using { appearanceOf(document, it)?.using { false } ?: true })
        }
        if (missing.isEmpty()) return
        missing.forEach { if (anew) it.requestResynthesis() else it.requestSynthesis() }
        val _ = page.update()
    }

    /** Whether a reader sees [annotation] on screen. */
    fun isShown(annotation: PDFAnnotation): Boolean = annotation.getObject().using(::isShown)

    /** Draws those of [chosen] a reader sees into the page's content, in their order, later ones on top. */
    fun draw(chosen: List<PDFAnnotation>) {
        val drawing = StringBuilder()
        page.getObject().using { pageObject ->
            xobjectsOf(pageObject).using { xobjects -> chosen.filter(::isShown).forEach { draw(it, xobjects, drawing) } }
            if (drawing.isNotEmpty()) append(pageObject, drawing.toString())
        }
    }

    /** Draws [annotation]'s appearance, if it has one, into [drawing], naming it in [xobjects]. */
    private fun draw(annotation: PDFAnnotation, xobjects: PDFObject, drawing: StringBuilder) {
        annotation.getObject().using { dictionary ->
            appearanceOf(document, dictionary)?.using { appearance ->
                val rect = PdfBox.of(dictionary.get(RECT).using { it.numbers() }) ?: return
                val bbox = PdfBox.of(appearance.get(BBOX).using { it.numbers() }) ?: return
                val matrix = AnnotationTransform.of(
                    rect = rect,
                    bbox = bbox,
                    formMatrix = PdfMatrix.of(appearance.get(MATRIX).using { it.numbers() }) ?: PdfMatrix.IDENTITY,
                    flags = annotation.flags,
                    pageRotation = page.getObject().using { it.getInheritable(ROTATE).using { r -> if (r.isNumber) r.asInteger() else 0 } },
                )
                // Nearly every appearance says it is a form, as it must to be drawn from the page; writing it again would only
                // make each one a changed object, in the file and in the step.
                if (appearance.get(SUBTYPE).using { FormValues.nameOf(it) } != FORM) {
                    document.newName(XOBJECT).using { appearance.put(TYPE, it) }
                    document.newName(FORM).using { appearance.put(SUBTYPE, it) }
                }
                val name = freeName(xobjects, NAME_PREFIX + (dictionary.takeIf { it.isIndirect }?.asIndirect() ?: 0))
                xobjects.put(name, appearance)
                drawing.append("q\n")
                matrix.values.forEach { drawing.append(number(it)).append(' ') }
                drawing.append("cm\n/").append(name).append(" Do\nQ\n")
            }
        }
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

    companion object {
        /**
         * Whether a reader sees [annotation], a dictionary, on screen, as `pdf_process_annot` decides with the usage "View",
         * and `pdf_run_annot` for a form field, which it draws only if it has a type and a name.
         */
        fun isShown(annotation: PDFObject): Boolean {
            val flags = annotation.get("F").using { if (it.isNumber) it.asInteger() else 0 }
            if (flags and HIDING_FLAGS != 0 || annotation.get(OPTIONAL_CONTENT).using { !it.isNull }) return false
            return annotation.get(SUBTYPE).using { FormValues.nameOf(it) } != "Widget" || isField(annotation)
        }

        /** Whether [widget] has the type and the name of a field, its own or inherited. */
        fun isField(widget: PDFObject): Boolean = FIELD_KEYS.all { key -> widget.getInheritable(key).using { !it.isNull } }

        /**
         * The normal appearance stream of [dictionary], an annotation's of [document]: `/AP /N`, or in it the one of its state
         * `/AS`.
         */
        fun appearanceOf(document: PDFDocument, dictionary: PDFObject): PDFObject? {
            val normal = dictionary.get(APPEARANCES).using { it.get(NORMAL) }
            if (normal.isStream) return normal
            val chosen = normal.using { states ->
                val state = dictionary.get(STATE).using { if (it.isName) it.text() else null }
                if (state == null || !states.isDictionary) null else streamAt(document, states, state)
            }
            return chosen?.takeIf { it.isStream } ?: chosen?.destroy().let { null }
        }

        /** What [states] has for [key], as [keyTexts] gives it; a stream is an object of its own, so its number finds it. */
        private fun streamAt(document: PDFDocument, states: PDFObject, key: String): PDFObject? {
            if (isPlain(key)) return states.get(key.removePrefix("/"))
            return states.entryTexts()[key]?.let(::numberIn)?.let { document.newIndirect(it, 0) }
        }

        private const val HIDING_FLAGS = PDFAnnotation.IS_INVISIBLE or PDFAnnotation.IS_HIDDEN or PDFAnnotation.IS_NO_VIEW
        private val FIELD_KEYS = listOf("FT", "T")
        private const val APPEARANCES = "AP"
        private const val NORMAL = "N"
        private const val STATE = "AS"
        private const val RECT = "Rect"
        private const val BBOX = "BBox"
        private const val MATRIX = "Matrix"
        private const val ROTATE = "Rotate"
        private const val TYPE = "Type"
        private const val SUBTYPE = "Subtype"
        private const val XOBJECT = "XObject"
        private const val FORM = "Form"
        private const val RESOURCES = "Resources"
        private const val CONTENTS = "Contents"
        private const val OPTIONAL_CONTENT = "OC"
        private const val NAME_PREFIX = "Flattened"
        private const val DECIMALS = 6
        private val NEWLINE = byteArrayOf('\n'.code.toByte())

        /** [value] as PDF writes a number: at most six decimals, never in exponent form. */
        private fun number(value: Float): String {
            if (value == 0f || !value.isFinite()) return "0"
            return value.toBigDecimal().setScale(DECIMALS, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
    }
}
