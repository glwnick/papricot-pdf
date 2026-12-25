// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import kotlin.math.ceil

/**
 * How a session signs its document digitally (docs/adr/0059-digital-signing.md). The engine writes the file and says what
 * is to be signed; whoever holds the key signs it ([DocumentSigner]), and the key never comes near the engine.
 */
interface DocumentSigning {
    /**
     * Writes the document with its edits and [signature] into [target], an empty private file, as a new version appended
     * after everything else, which [signer] signs, then opens what it wrote and checks it: it parses, has the same pages,
     * and its last signature is the one [signer] made, over the whole file.
     *
     * The session goes on as before, with its unsaved edits and its undo steps, and the caller owns [target] either way:
     * the signed document is another file.
     *
     * Throws [IllegalArgumentException] if [signature] cannot be placed: the field is no signature field, is signed
     * already or is read-only, the document's certification does not allow it ([requireAllowed]), or the picture is none
     * MuPDF reads; [IllegalStateException] if the document cannot be
     * signed (it is not a PDF, or the file would be larger than [MAX_SIGNED_BYTES]); whatever [signer] throws; and
     * [DocumentDamagedException] if writing fails or what was written does not pass the check. Cancelling the call does
     * not stop it once it has begun.
     */
    suspend fun sign(signature: NewSignature, signer: DocumentSigner, target: WritableDocumentFile): SignReport

    /**
     * How a signature that looks like [look] will show in a field [width] by [height] points large, on white paper, with
     * [zoom] pixels to a point; the caller closes it. Throws [IllegalArgumentException] if the field is smaller than
     * [SignaturePlace.MIN_SIDE], the image larger than [RenderRequest.MAX_PIXELS], or the picture none MuPDF reads.
     */
    suspend fun previewSignature(look: SignatureAppearance, width: Float, height: Float, zoom: Float): RenderedPixels

    companion object {
        /** The pixels of a preview of [width] by [height] points at [zoom]; throws [IllegalArgumentException] if there is none. */
        fun previewRegion(width: Float, height: Float, zoom: Float): PixelRegion {
            require(width >= SignaturePlace.MIN_SIDE && height >= SignaturePlace.MIN_SIDE) { "A signature needs room: $width by $height" }
            require(zoom > 0f && zoom <= RenderRequest.MAX_ZOOM) { "Zoom must be in (0, ${RenderRequest.MAX_ZOOM}]: $zoom" }
            val region = PixelRegion(0, 0, ceil(width * zoom).toInt(), ceil(height * zoom).toInt())
            require(
                region.pixelCount <= RenderRequest.MAX_PIXELS
            ) { "The preview is larger than ${RenderRequest.MAX_PIXELS} pixels: $region" }
            return region
        }

        /** The largest signed file: where a signature lies in its file is written in 32 bits. */
        const val MAX_SIGNED_BYTES: Long = Int.MAX_VALUE.toLong()

        /** Throws [IllegalArgumentException] if signing at [place] would break the document's [certification]. */
        fun requireAllowed(certification: Certification?, place: SignaturePlace) {
            require(certification != Certification.NoChanges) { "The document's certification allows no changes" }
            require(certification == null || place is SignaturePlace.Field) { "The document's certification allows no new field" }
        }
    }
}

/** What signing wrote: [size] bytes, whose signature is in the field [fieldName]. */
data class SignReport(val fieldName: String, val size: Long)

/** Holds the key a document is signed with. */
interface DocumentSigner {
    /** Room the signature needs in the file, at most [MAX_SIGNATURE_BYTES]; [sign] never returns more. */
    val maxBytes: Int

    /**
     * The signature, a detached CMS one (`ETSI.CAdES.detached`), over the content whose SHA-256 digest is [digest]. Called
     * once, on a thread that may wait. Whatever it throws ends the signing.
     */
    fun sign(digest: ByteArray): ByteArray

    companion object {
        /** More than any chain of certificates needs. */
        const val MAX_SIGNATURE_BYTES: Int = 128 * 1024
    }
}

/**
 * A digital signature to make: where it goes, how it looks there, and what it says to other apps: the [signerName], and why
 * ([reason]) and where ([location]) it was signed, both empty for nothing.
 */
data class NewSignature(
    val place: SignaturePlace,
    val look: SignatureAppearance,
    val signerName: String,
    val reason: String = "",
    val location: String = "",
) {
    init {
        for (text in listOf(signerName, reason, location)) {
            require(text.trim() == text && text.length <= MAX_TEXT) { "A signature's texts are trimmed and at most $MAX_TEXT characters" }
        }
    }

    companion object {
        /** The longest name, reason or location. */
        const val MAX_TEXT: Int = 200
    }
}

/** Where a digital signature goes. */
sealed interface SignaturePlace {
    val page: PageIndex

    /** The signature field shown by [widget] ([DocumentForms.formWidgets]), which is still empty. */
    data class Field(override val page: PageIndex, val widget: WidgetId) : SignaturePlace

    /** A new signature field over [bounds], in points from the page's top left, as the page is displayed. */
    data class NewField(override val page: PageIndex, val bounds: Rect) : SignaturePlace {
        init {
            require(bounds.width >= MIN_SIDE && bounds.height >= MIN_SIDE) { "A signature needs room: $bounds" }
        }
    }

    companion object {
        /** The shortest side of a new field, in points. */
        const val MIN_SIDE: Float = 8f
    }
}

/**
 * What a digital signature shows on the page: a [picture] (a PNG or JPEG, such as a handwritten signature; null for none)
 * beside its [lines] of text in a wide field, above them in another, the first line a little larger. Text is black.
 */
class SignatureAppearance(val picture: ByteArray?, val lines: List<String>) {
    init {
        require(picture == null || picture.size in 1..Stamp.MAX_PICTURE_BYTES) { "A picture has 1 to ${Stamp.MAX_PICTURE_BYTES} bytes" }
        require(lines.size <= MAX_LINES) { "A signature shows at most $MAX_LINES lines: ${lines.size}" }
        require(
            lines.all { it.isNotBlank() && it.length <= MAX_LINE }
        ) { "A line of a signature is not blank and at most $MAX_LINE characters" }
        require(picture != null || lines.isNotEmpty()) { "A signature shows something" }
    }

    override fun equals(other: Any?): Boolean =
        other is SignatureAppearance && lines == other.lines && picture.contentEquals(other.picture)

    override fun hashCode(): Int = 31 * lines.hashCode() + picture.contentHashCode()

    override fun toString(): String = "SignatureAppearance(${picture?.size ?: 0} bytes, $lines)"

    companion object {
        const val MAX_LINES: Int = 8

        /** The longest line, which holds a label and the longest text of a [NewSignature]. */
        const val MAX_LINE: Int = 300
    }
}
