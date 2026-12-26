// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PdfVersion
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.XfaForm
import java.io.IOException

/**
 * A document described in code, opened by [FakeDocumentEngine].
 * Pass [asSource] to `DocumentEngine.open`. [pageLabels] are the label ranges as a file would list them.
 */
data class FakeDocument(
    val pages: List<FakePage>,
    val password: String? = null,
    val metadata: DocumentMetadata = DocumentMetadata(),
    val outline: List<OutlineItem> = emptyList(),
    val pageLabels: List<PageLabelRange> = emptyList(),
    val repaired: Boolean = false,
    val version: PdfVersion? = PdfVersion(1, 7),
    val security: DocumentSecurity = DocumentSecurity(),
    /** Opens a document that has a [password] too, as its owner, which denies nothing. */
    val ownerPassword: String? = null,
    val signatureCount: Int = 0,
    /** How many of the signature fields are signed; all of them unless it says otherwise. */
    val signedCount: Int = signatureCount,
    val certification: Certification? = null,
    /** What is known of the signatures, the one made last at the end. */
    val signatures: List<FakeSignature> = emptyList(),
    /** Has bytes before its PDF header, so it is saved anew rather than appended to, as a repaired file is. */
    val bytesBeforeHeader: Boolean = false,
    /** The default values of form fields, by name, which a reset gives them; a field not here has none. */
    val fieldDefaults: Map<String, List<String>> = emptyMap(),
    val xfa: XfaForm = XfaForm.None,
    /** What the document holds besides its metadata, comments and links that its pages do not show, and how much of it. */
    val hiddenData: Map<HiddenData, Int> = emptyMap(),
) {
    init {
        require(pages.isNotEmpty()) { "A document has at least one page" }
    }

    /** A source that [FakeDocumentEngine] recognizes as this document. A real engine finds no document in it. */
    fun asSource(name: String = "fake.pdf"): FakeDocumentSource = FakeDocumentSource(name, this)

    /** This document protected as [protection] says. */
    internal fun with(protection: Protection): FakeDocument = when (protection) {
        Protection.None -> copy(password = null, ownerPassword = null, security = DocumentSecurity())
        is Protection.Passwords -> copy(
            password = protection.open?.composed,
            ownerPassword = protection.owner.composed,
            security = DocumentSecurity(Encryption(EncryptionMethod.Aes, keyBits = 256), protection.denied),
        )
    }
}

/**
 * One page of a [FakeDocument].
 *
 * Rendering paints [paperColor], then each of [boxes] in order, so later boxes cover earlier ones, then the
 * [annotations] that have an interior color, each as an opaque box of that color over its bounds.
 * Text is not painted; [text] only feeds text extraction and search.
 * A [damaged] page has a size, but rendering, text, search and links fail with `DocumentDamagedException`.
 * An [unloadable] page is damaged so badly that it cannot be loaded at all: even `pageSize` fails, and `pageSizes`
 * reports null for it, as with a real engine.
 */
data class FakePage(
    val size: PageSize = A4,
    val paperColor: Int = WHITE,
    val boxes: List<FakeBox> = emptyList(),
    val text: List<FakeTextRun> = emptyList(),
    val links: List<Link> = emptyList(),
    val annotations: List<Annotation> = emptyList(),
    /** The widgets of form fields on the page; a field's widgets are those of its name, on any page. */
    val widgets: List<FormWidget> = emptyList(),
    val damaged: Boolean = false,
    val unloadable: Boolean = false,
) {
    companion object {
        val A4: PageSize = PageSize(595f, 842f)

        /** Opaque white as an ARGB color int. */
        const val WHITE: Int = -0x1
    }
}

/**
 * A filled rectangle; [color] is an ARGB color int, so `0xFF2E6B40.toInt()` is opaque green. One that [isPicture] stands
 * for an image, reported by `pictures`.
 */
data class FakeBox(val bounds: Rect, val color: Int, val isPicture: Boolean = false)

/**
 * One line of text occupying [bounds]. Characters are assumed to be equally wide, which is how search hits get their
 * position. A query only matches inside a single run. With [rightToLeft], the first character is the one on the right.
 */
data class FakeTextRun(val text: String, val bounds: Rect, val rightToLeft: Boolean = false) {
    init {
        require(text.isNotEmpty()) { "A text run has at least one character" }
    }
}

/** A source of a [FakeDocument]. Opening it after [close] fails with a read error, as a closed file would. */
class FakeDocumentSource internal constructor(override val name: String, val document: FakeDocument) : DocumentSource {
    @Volatile
    var isClosed: Boolean = false
        private set

    override val size: Long get() = PLACEHOLDER.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (isClosed) throw IOException("$name is closed")
        if (position >= PLACEHOLDER.size) return -1
        val count = minOf(length.toLong(), PLACEHOLDER.size - position).toInt()
        PLACEHOLDER.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }

    override fun close() {
        isClosed = true
    }

    override fun toString(): String = "FakeDocumentSource($name, ${document.pages.size} pages)"

    private companion object {
        val PLACEHOLDER = "Papricot fake document; only FakeDocumentEngine reads it.\n".encodeToByteArray()
    }
}

/** These with the details [edit] sets; a blank one is none. */
internal fun DocumentMetadata.with(edit: DocumentEdit.SetDetails): DocumentMetadata = copy(
    title = edit.title.ifBlank { null },
    author = edit.author.ifBlank { null },
    subject = edit.subject.ifBlank { null },
    keywords = edit.keywords.ifBlank { null },
)
