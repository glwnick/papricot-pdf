// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.SignatureClaims
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.model.Certification

/** The signatures of a document as they cross binder (docs/adr/0062-signature-validation.md); their contents go apart, in parts. */
internal object ReadSignatures {
    /** The most bytes of a signature one reply holds. */
    const val PART_BYTES = 256 * 1024

    fun encode(signature: DocumentSignature) = ReadSignatureParcel().apply {
        fieldName = signature.fieldName
        format = signature.format.ordinal
        contentsSize = signature.contents.size
        covered = signature.covered?.let { longArrayOf(it.firstEnd, it.secondStart, it.end) }
        later = signature.later.ordinal
        certification = signature.claims.certification?.ordinal ?: -1
        name = signature.claims.name
        reason = signature.claims.reason
        location = signature.claims.location
        time = signature.claims.time
    }

    /** What [parcel] costs in a reply: its texts, and generously the rest. */
    fun bytesOf(parcel: ReadSignatureParcel): Long = textsOf(parcel).sumOf { it.length.toLong() * Char.SIZE_BYTES } + OTHER_BYTES

    private fun textsOf(parcel: ReadSignatureParcel): List<String> =
        with(parcel) { listOf(fieldName, name, reason, location, time) }.map { it.orEmpty() }

    /** The signature in [parcel] with its [contents]; throws [IllegalArgumentException] if it is none. */
    fun decode(parcel: ReadSignatureParcel, contents: ByteArray): DocumentSignature {
        val texts = textsOf(parcel)
        require(texts.all { it.length <= DocumentSignature.MAX_TEXT }) { "A text longer than any the engine sends" }
        val covered = parcel.covered?.let {
            require(it.size == COVERED_NUMBERS) { "Not two parts of a file" }
            SignedBytes(it[0], it[1], it[2])
        }
        val certified = if (parcel.certification < 0) null else Certification.entries.at(parcel.certification)
        return DocumentSignature(
            fieldName = texts.first(),
            format = SignatureFormat.entries.at(parcel.format),
            contents = contents,
            covered = covered,
            later = LaterChanges.entries.at(parcel.later),
            claims = with(parcel) { SignatureClaims(name.orEmpty(), reason.orEmpty(), location.orEmpty(), time.orEmpty(), certified) },
        )
    }

    private fun <T> List<T>.at(ordinal: Int): T = requireNotNull(getOrNull(ordinal)) { "No $ordinal of $this" }

    private const val COVERED_NUMBERS = 3
    private const val OTHER_BYTES = 128L
}
