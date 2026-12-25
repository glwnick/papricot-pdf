// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.Certification

/**
 * What a session tells about the digital signatures in its document, for whoever checks them
 * (docs/adr/0062-signature-validation.md). The engine reads the file and says what each signature covers and what came
 * after it; whether the signature itself is right, and who made it, is worked out where the certificates are.
 */
interface DocumentSignatureReading {
    /**
     * The document's signatures, the one made last at the end, as in the file the session reads the document from: the one it
     * was opened from or last saved to, without its unsaved edits. The first [DocumentSignature.MAX_IN_DOCUMENT] if there
     * are more, none if the document is no PDF. Throws [DocumentDamagedException] if the file cannot be read again.
     */
    suspend fun signatures(): List<DocumentSignature>

    /**
     * The digest by [algorithm] of the bytes [covered] of that same file; throws [IllegalArgumentException] if the file has
     * fewer, and [DocumentDamagedException] if they cannot be read.
     */
    suspend fun digestOf(covered: SignedBytes, algorithm: DigestAlgorithm): ByteArray
}

/** A digital signature in a document. Every text is as the file says, which anyone may have written. */
class DocumentSignature(
    /** The full name of its field. */
    val fieldName: String,
    val format: SignatureFormat,
    /** The signature itself, at most [MAX_CONTENTS] bytes, with whatever fills the room after it; empty if there was more. */
    val contents: ByteArray,
    /** What it covers; null if that is not all of a version of the file but the signature itself, as it must be. */
    val covered: SignedBytes?,
    val later: LaterChanges,
    val claims: SignatureClaims = SignatureClaims(),
) {
    override fun equals(other: Any?): Boolean = other is DocumentSignature && parts == other.parts && contents.contentEquals(other.contents)

    override fun hashCode(): Int = 31 * parts.hashCode() + contents.contentHashCode()

    override fun toString(): String = "DocumentSignature($parts, ${contents.size} bytes)"

    private val parts get() = listOf(fieldName, format, covered, later, claims)

    companion object {
        /** Far more than any real document has. */
        const val MAX_IN_DOCUMENT: Int = 64

        /** Several times what the longest real ones need, which hold lists of revoked certificates. */
        const val MAX_CONTENTS: Int = 4 * 1024 * 1024

        /** The longest text of a signature, all told. */
        const val MAX_TEXT: Int = 1024
    }
}

/**
 * What a signature says about itself besides the certificate: a name, why and where, and when, as a PDF date, each empty for
 * nothing; and what may change after it ([certification]), if it certifies the document.
 */
data class SignatureClaims(
    val name: String = "",
    val reason: String = "",
    val location: String = "",
    val time: String = "",
    val certification: Certification? = null,
)

/** How a signature is written (`/SubFilter`). */
enum class SignatureFormat {
    /** A detached CMS signature: what nearly every program writes. */
    Cms,

    /** A timestamp of the document, by a service that vouches for the time, not a person's signature. */
    Timestamp,

    /** One of the formats PDF 2.0 gave up, or one no standard knows. */
    Other,
}

/** The bytes of a file a signature covers: up to [firstEnd], and from [secondStart] to [end]. Between them is the signature. */
data class SignedBytes(val firstEnd: Long, val secondStart: Long, val end: Long) {
    init {
        require(firstEnd in 1..<secondStart && secondStart <= end) { "Not two parts of a file: $firstEnd, $secondStart, $end" }
    }
}

/** What changed in a file after a signature was made, each more than the one before. */
enum class LaterChanges {
    /** Nothing: what is shown is what was signed. */
    None,

    /** Only what the pages do not show, such as the document's properties, or what proves the signatures later on. */
    Details,

    /** Its form was filled in, or signature fields were added or signed. */
    Forms,

    /** Something else: pages, annotations, or what they are made of. */
    Other,

    /** The signed version cannot be told from the rest of the file, so neither can what changed. */
    Unknown,
}

/** The digests signatures are made with. */
enum class DigestAlgorithm(val javaName: String) {
    Sha1("SHA-1"),
    Sha224("SHA-224"),
    Sha256("SHA-256"),
    Sha384("SHA-384"),
    Sha512("SHA-512"),
}
