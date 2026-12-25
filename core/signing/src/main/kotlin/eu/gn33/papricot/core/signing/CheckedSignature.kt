// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.model.Certification
import java.security.cert.X509Certificate
import java.time.Instant

/** What can be said of a signature in a word, from the best on (docs/adr/0062-signature-validation.md). */
enum class SignatureVerdict {
    /** What was signed is as it was, and who signed it is trusted. */
    Valid,

    /** The signature is right, but nobody this device or the user trusts vouches for who made it. */
    NotTrusted,

    /** The signature is right for what was signed, but the document was changed since in more than its form. */
    ChangedLater,

    /** It could not be checked: it is damaged, or of a kind this app does not know, or what changed since cannot be told. */
    NotChecked,

    /** What was signed is not as it was, or the signature is another's. */
    Invalid,
}

/** Whether what a signature covers is what was signed. */
enum class SignatureIntegrity { Intact, Broken, Unreadable }

/** Why a certificate is trusted, or why not. */
enum class CertificateTrust(val isTrusted: Boolean) {
    /** An authority Android trusts vouches for it. */
    BySystem(true),

    /** The user trusts it, or an authority that vouches for it. */
    ByUser(true),

    /** It is one of the user's own. */
    Own(true),

    /** Nobody trusted vouches for it. */
    Unknown(false),

    /** Its time has run out. */
    Expired(false),
    NotYetValid(false),

    /** It says it is for something else than signing. */
    NotForSigning(false),

    /** The signature was made in a way that can be forged today. */
    Outdated(false),
}

/** A time a timestamp service states, with a signature of its own by [service], which is trusted as [trust] says. */
class Timestamp(val time: Instant, val service: X509Certificate, val trust: CertificateTrust)

/**
 * What came of checking [signature]: whether it is whole ([integrity]), the certificates in it, the signer's own first
 * ([chain], empty if it could not be read), and whether that one is trusted ([trust]). [timestamp] is the one a service
 * made for it, if it has one that is right. Nothing says whether a certificate was revoked, as this app never goes online.
 */
class CheckedSignature(
    val signature: DocumentSignature,
    val integrity: SignatureIntegrity,
    val chain: List<X509Certificate>,
    val trust: CertificateTrust,
    val timestamp: Timestamp?,
) {
    val signer: X509Certificate? get() = chain.firstOrNull()

    /** Whether it only states the time of the document, and nobody signed it. */
    val isTimestamp: Boolean get() = signature.format == SignatureFormat.Timestamp

    /** Whether the document was changed since in a way its signer did not allow. */
    val breaksCertification: Boolean get() = when (signature.claims.certification) {
        Certification.NoChanges -> signature.later > LaterChanges.Details
        Certification.Forms, Certification.FormsAndAnnotations, null -> false
    }

    val verdict: SignatureVerdict get() = when {
        integrity == SignatureIntegrity.Broken || signature.covered == null -> SignatureVerdict.Invalid
        integrity == SignatureIntegrity.Unreadable || signature.later == LaterChanges.Unknown -> SignatureVerdict.NotChecked
        signature.later == LaterChanges.Other || breaksCertification -> SignatureVerdict.ChangedLater
        !trust.isTrusted -> SignatureVerdict.NotTrusted
        else -> SignatureVerdict.Valid
    }
}

/** What to say of a document with these signatures: the worst of them. A timestamp nobody trusts takes nothing from the others. */
fun List<CheckedSignature>.verdict(): SignatureVerdict {
    val people = filterNot { it.isTimestamp && it.verdict == SignatureVerdict.NotTrusted }.ifEmpty { this }
    return people.maxOf { it.verdict }
}
