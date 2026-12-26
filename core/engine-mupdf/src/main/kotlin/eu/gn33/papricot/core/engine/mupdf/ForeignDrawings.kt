// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFObject

/** Copies the drawings of annotations as [objects] does, into [sink]. Used under the lock of both documents. */
internal class ForeignDrawings(private val sink: ObjectSink, private val objects: ForeignObjects) {
    /** The drawings of [annotation] without resources of their own, which use the page's, for the caller to let go. */
    fun usingPageResources(annotation: PDFObject): List<PDFObject> = drawingsOf(annotation).filterNot(::letGoWithResources)

    /** Whether [drawing] has resources of its own, and is let go for it. */
    private fun letGoWithResources(drawing: PDFObject): Boolean =
        drawing.get(RESOURCES).using { !it.isNull }.also { if (it) drawing.destroy() }

    private fun drawingsOf(annotation: PDFObject): List<PDFObject> = annotation.get(APPEARANCES).using { looks ->
        valuesOf(looks).flatMap { look -> if (look.isStream) listOf(look) else look.using(::valuesOf) }
    }

    private fun valuesOf(dictionary: PDFObject): List<PDFObject> =
        if (dictionary.isDictionary) List(dictionary.size(), dictionary::valueAt) else emptyList()

    /** Gives [copy] the drawings of [original]. */
    fun put(original: PDFObject, copy: PDFObject) = original.get(APPEARANCES).using { looks ->
        if (!looks.isDictionary) return@using
        if (!sink.isEdited) return@using objects.withCopyOf(looks) { copy.put(APPEARANCES, it) }
        // MuPDF writes a drawing that is new in this session again in place, for every annotation that shares it.
        ownDrawings(looks).using { copy.put(APPEARANCES, it) }
    }

    private fun ownDrawings(looks: PDFObject, isState: Boolean = false): PDFObject = sink.values.newDictionary().also { copy ->
        looks.forEachEntry { key, look ->
            when {
                look.isStream && look.isIndirect -> sink.reference(objects.ownCopyOf(look)) { copy.put(key, it) }
                look.isDictionary && !isState -> ownDrawings(look, isState = true).using { copy.put(key, it) }
            }
        }
    }

    private companion object {
        const val RESOURCES = "Resources"
        const val APPEARANCES = "AP"
    }
}
