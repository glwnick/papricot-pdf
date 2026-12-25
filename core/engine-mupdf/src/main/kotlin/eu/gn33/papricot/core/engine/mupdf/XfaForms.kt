// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.model.XfaForm

/**
 * The XFA form of a PDF (`/AcroForm /XFA`), which MuPDF does not read (docs/adr/0054-reset-flatten-xfa.md). Called under the
 * document lock.
 */
internal object XfaForms {
    private const val XFA = "XFA"

    /** `/SigFlags`: the document has a signature, which a save that is not appended breaks. */
    private const val APPEND_ONLY = 1 shl 1

    /**
     * The XFA form of [document], which has [fillable] widgets to fill in on its pages: one with any is shown there, one
     * without that says it is still to be drawn, or that has no fields at all, is not.
     */
    fun kindOf(document: PDFDocument, fillable: Int): XfaForm = document.withForm { catalog, form ->
        when {
            form.get(XFA).using { it.isNull } -> XfaForm.None
            fillable > 0 -> XfaForm.Static
            catalog.get("NeedsRendering").using { it.isBoolean && it.asBoolean() } -> XfaForm.Dynamic
            form.get("Fields").using { it.isArray && it.size() > 0 } -> XfaForm.Static
            else -> XfaForm.Dynamic
        }
    }

    /**
     * Takes the XFA form out of [document], whose fields changed: apps that read it would show its values, which are the
     * old ones, over those of the fields. It stays in a signed document, where taking it out would count as tampering.
     */
    fun dropUnlessSigned(document: PDFDocument) {
        if (!isSigned(document)) document.withForm { _, form -> drop(form) }
    }

    /**
     * Takes the XFA form out of [document] before its first signature, as apps that read it would show the document without
     * the signature. It stays where it is all there is to show: the pages of such a document only ask for another app.
     */
    fun dropToSign(document: PDFDocument) {
        val isAllThereIs = document.withForm { catalog, _ -> catalog.get("NeedsRendering").using { it.isBoolean && it.asBoolean() } }
        if (!isAllThereIs) dropUnlessSigned(document)
    }

    /** Whether [document] says it is signed. */
    fun isSigned(document: PDFDocument): Boolean = document.withForm { _, form ->
        form.get("SigFlags").using { if (it.isNumber) it.asInteger() else 0 } and APPEND_ONLY != 0
    }

    /** Takes the XFA form out of [form]. */
    fun drop(form: PDFObject) {
        form.forget(XFA)
    }
}

/** Runs [block] on the catalog and the form (`/AcroForm`) of this document, which is null if it has none. */
internal inline fun <T> PDFDocument.withForm(block: (PDFObject, PDFObject) -> T): T = trailer.using { trailer ->
    trailer.get("Root").using { catalog -> catalog.get("AcroForm").using { form -> block(catalog, form) } }
}
