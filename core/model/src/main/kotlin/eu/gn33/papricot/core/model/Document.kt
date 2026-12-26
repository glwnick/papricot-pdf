// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/**
 * Facts about an open document that do not change while it is open.
 * [repaired] is true if the file is damaged and the engine had to repair it to open it (in memory; the file itself is
 * not changed), so content may be missing. [version] is the PDF version the file declares, if the engine knows it, and
 * [security] how it is encrypted and what it does not allow. [signatureCount] is the number of signature fields the
 * document has, signed or not, and [fillableWidgetCount] the number of widgets of its form fields a reader can fill in
 * (text fields, checkboxes, radio buttons and choices that are not read-only), and [signableWidgetCount] that of its empty
 * signature fields a reader can sign. [signedCount] of the signature fields are signed, and [certification] says what a
 * signature that certifies the document allows after it, if there is one. [savedInFull] is true if a save writes
 * the document anew instead of appending to the file, which breaks any signatures it has; the engine sets it, at least
 * for a repaired document. [xfa] says whether its form is also, or only, an XFA one.
 */
data class DocumentInfo(
    val pageCount: Int,
    val metadata: DocumentMetadata = DocumentMetadata(),
    val repaired: Boolean = false,
    val version: PdfVersion? = null,
    val security: DocumentSecurity = DocumentSecurity(),
    val signatureCount: Int = 0,
    val savedInFull: Boolean = repaired,
    val fillableWidgetCount: Int = 0,
    val xfa: XfaForm = XfaForm.None,
    val signableWidgetCount: Int = 0,
    val signedCount: Int = 0,
    val certification: Certification? = null,
) {
    init {
        require(pageCount >= 1) { "A document has at least one page: $pageCount" }
        require(signatureCount >= 0) { "Signature count must not be negative: $signatureCount" }
        require(fillableWidgetCount >= 0) { "Widget count must not be negative: $fillableWidgetCount" }
        require(signableWidgetCount >= 0) { "Widget count must not be negative: $signableWidgetCount" }
        require(signedCount in 0..signatureCount) { "$signedCount of $signatureCount signature fields cannot be signed" }
    }
}

/**
 * What may change in a document after a signature that certifies it (`DocMDP`, ISO 32000-1, 12.8.2.2) without breaking that
 * certification. None lets anyone add a signature field.
 */
enum class Certification {
    /** Nothing, so it cannot be signed again either. */
    NoChanges,

    /** Its form may be filled in, and its own signature fields signed. */
    Forms,

    /** As [Forms], and annotations may be added, changed and removed. */
    FormsAndAnnotations,
}

/** The XFA form in a PDF, a kind of form of its own that Papricot does not show (docs/adr/0054-reset-flatten-xfa.md). */
enum class XfaForm {
    None,

    /** The pages show the form and have its fields, which the XFA form repeats: it can be read and filled in. */
    Static,

    /** The pages are not the form, only what is shown in its place: it is drawn from the XFA form alone. */
    Dynamic,
}

/**
 * What the document says of itself, exactly as written in the file, but for a text longer than [MAX_TEXT], which is cut there.
 * Every field is optional; dates keep the PDF date syntax (for example `D:20261126120000Z`).
 */
data class DocumentMetadata(
    val title: String? = null,
    val author: String? = null,
    val subject: String? = null,
    val keywords: String? = null,
    val creator: String? = null,
    val producer: String? = null,
    val creationDate: String? = null,
    val modificationDate: String? = null,
) {
    companion object {
        /** The longest text in characters: far beyond any real one, and what passes between the processes for all of them. */
        const val MAX_TEXT: Int = 10_000
    }
}

/** A PDF version, as in "1.7" ([major] 1, [minor] 7) or "2.0". */
data class PdfVersion(val major: Int, val minor: Int) {
    init {
        require(major >= 0 && minor >= 0) { "Not a version: $major.$minor" }
    }

    override fun toString(): String = "$major.$minor"
}

/**
 * How a document is protected: its [encryption], if it is encrypted, and the uses its author does not allow ([denied]),
 * as they apply to the reader: a document opened with its owner password denies nothing. [deniedToOthers] is what it denies to
 * whoever does not give that password.
 */
data class DocumentSecurity(
    val encryption: Encryption? = null,
    val denied: Set<DocumentPermission> = emptySet(),
    val deniedToOthers: Set<DocumentPermission> = denied,
)

/** How a document is encrypted: with [method], using a key of [keyBits] bits, if that is known. */
data class Encryption(val method: EncryptionMethod, val keyBits: Int? = null)

enum class EncryptionMethod { Rc4, Aes, Unknown }

/** What the author of a document can allow or deny (PDF 32000-2, table 22). */
enum class DocumentPermission { Print, PrintHighQuality, Copy, Accessibility, Edit, Annotate, FillForms, Assemble }

/** Where a link or outline entry leads. */
sealed interface LinkTarget {
    /**
     * A place inside the same document; [point] is the top left of the destination view, if the file says how far down the
     * page that is (one that gives no more is at the page's left edge).
     */
    data class Page(val page: PageIndex, val point: Point? = null) : LinkTarget

    /**
     * A URI outside the document. It is shown to the user in full and never opened automatically. A website written
     * without its scheme ("www.example.com") is completed with https.
     */
    data class External(val uri: String) : LinkTarget
}

/** A clickable area on a page. */
data class Link(val bounds: Rect, val target: LinkTarget)

/** One entry of the document outline (table of contents). */
data class OutlineItem(
    val title: String,
    val target: LinkTarget?,
    val children: List<OutlineItem> = emptyList(),
)
