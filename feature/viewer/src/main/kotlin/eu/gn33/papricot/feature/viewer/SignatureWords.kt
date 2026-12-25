// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.Context
import android.text.format.DateUtils
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.signing.CertificateTrust
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.SignatureIntegrity
import eu.gn33.papricot.core.signing.SignatureVerdict
import eu.gn33.papricot.core.signing.isSelfSigned
import eu.gn33.papricot.core.signing.issuerName
import eu.gn33.papricot.core.signing.subjectName
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.time.ZoneId
import java.util.Date

/** A line about a signature: a [label] and what there is to say. Text the document gives ([isGiven]) keeps its own direction. */
internal class SignatureFact(val label: Int, val value: String, val isGiven: Boolean = false)

/**
 * What the app says of signatures (docs/adr/0062-signature-validation.md), in words that claim no more than was checked:
 * a time is the signer's word unless a trusted service states it, and nobody was asked whether a certificate still counts.
 */
internal class SignatureWords(private val context: Context) {
    /** What to say of the whole document, once. */
    fun notice(verdict: SignatureVerdict): String = context.getString(
        when (verdict) {
            SignatureVerdict.Valid -> R.string.viewer_signed_valid
            SignatureVerdict.NotTrusted -> R.string.viewer_signed_not_trusted
            SignatureVerdict.ChangedLater -> R.string.viewer_signed_changed
            SignatureVerdict.NotChecked -> R.string.viewer_signed_not_checked
            SignatureVerdict.Invalid -> R.string.viewer_signed_invalid
        },
    )

    /** Who made [signature], by its certificate; what the signature itself says counts only where there is none. */
    fun signer(signature: CheckedSignature): String {
        val certified = signature.signer?.subjectName?.shown.orEmpty()
        return certified.ifEmpty { signature.signature.claims.name }.ifEmpty { context.getString(R.string.viewer_signature_unnamed) }
    }

    fun verdict(signature: CheckedSignature): String = context.getString(
        when (signature.verdict) {
            SignatureVerdict.Valid -> if (signature.isTimestamp) R.string.viewer_timestamp_valid else R.string.viewer_signature_valid
            SignatureVerdict.NotTrusted ->
                if (signature.isTimestamp) R.string.viewer_timestamp_not_trusted else R.string.viewer_signature_not_trusted
            SignatureVerdict.ChangedLater -> R.string.viewer_signature_changed
            SignatureVerdict.NotChecked -> R.string.viewer_signature_not_checked
            SignatureVerdict.Invalid -> R.string.viewer_signature_invalid
        },
    )

    /** What was checked of [signature], and what it says of itself. */
    fun facts(signature: CheckedSignature): List<SignatureFact> {
        val claims = signature.signature.claims
        return listOfNotNull(
            SignatureFact(R.string.viewer_signature_document, integrity(signature)),
            if (signature.integrity == SignatureIntegrity.Intact) {
                SignatureFact(
                    R.string.viewer_signature_later,
                    later(signature)
                )
            } else {
                null
            },
            if (signature.chain.isEmpty()) null else SignatureFact(R.string.viewer_signature_who, trust(signature)),
            time(signature)?.let { SignatureFact(R.string.viewer_signature_time, it) },
            claims.reason.ifEmpty { null }?.let { SignatureFact(R.string.viewer_signature_reason, it, isGiven = true) },
            claims.location.ifEmpty { null }?.let { SignatureFact(R.string.viewer_signature_location, it, isGiven = true) },
            claims.certification?.let { SignatureFact(R.string.viewer_signature_allows, allowed(it)) },
        )
    }

    private fun integrity(signature: CheckedSignature): String = context.getString(
        when {
            signature.signature.covered == null -> R.string.viewer_signature_document_partly
            signature.integrity == SignatureIntegrity.Intact -> R.string.viewer_signature_document_intact
            signature.integrity == SignatureIntegrity.Broken -> R.string.viewer_signature_document_broken
            else -> R.string.viewer_signature_document_unreadable
        },
    )

    private fun later(signature: CheckedSignature): String {
        val changes = context.getString(
            when (signature.signature.later) {
                LaterChanges.None -> R.string.viewer_signature_later_none
                LaterChanges.Details -> R.string.viewer_signature_later_details
                LaterChanges.Forms -> R.string.viewer_signature_later_forms
                LaterChanges.Other -> R.string.viewer_signature_later_other
                LaterChanges.Unknown -> R.string.viewer_signature_later_unknown
            },
        )
        return if (signature.breaksCertification) changes + " " + context.getString(R.string.viewer_signature_later_forbidden) else changes
    }

    private fun trust(signature: CheckedSignature): String {
        val certificate = signature.chain.first()
        val unknown = if (certificate.isSelfSigned) R.string.viewer_signature_who_self else R.string.viewer_signature_who_unknown
        return when (signature.trust) {
            CertificateTrust.BySystem -> context.getString(R.string.viewer_signature_who_system)
            CertificateTrust.ByUser -> context.getString(R.string.viewer_signature_who_user)
            CertificateTrust.Own -> context.getString(R.string.viewer_signature_who_own)
            CertificateTrust.Unknown -> context.getString(unknown)
            CertificateTrust.Expired -> context.getString(R.string.viewer_signature_who_expired, day(certificate.notAfter))
            CertificateTrust.NotYetValid -> context.getString(R.string.viewer_signature_who_early, day(certificate.notBefore))
            CertificateTrust.NotForSigning -> context.getString(R.string.viewer_signature_who_purpose)
            CertificateTrust.Outdated -> context.getString(R.string.viewer_signature_who_outdated)
        }
    }

    private fun time(signature: CheckedSignature): String? {
        val timestamp = signature.timestamp
        if (timestamp != null) {
            val service = timestamp.service.subjectName.shown.ifEmpty { context.getString(R.string.viewer_signature_unnamed) }
            val isKnown = timestamp.trust.isTrusted
            val said = if (isKnown) R.string.viewer_signature_time_stamped else R.string.viewer_signature_time_stamped_unknown
            return context.getString(said, moment(timestamp.time.toEpochMilli()), service)
        }
        val stated = PdfDate.parse(signature.signature.claims.time, ZoneId.systemDefault()) ?: return null
        val shown = if (stated.precision == PdfDate.Precision.Time) moment(stated.epochMillis) else day(Date(stated.epochMillis))
        return context.getString(R.string.viewer_signature_time_stated, shown)
    }

    private fun allowed(certification: Certification): String = context.getString(
        when (certification) {
            Certification.NoChanges -> R.string.viewer_signature_allows_nothing
            Certification.Forms -> R.string.viewer_signature_allows_forms
            Certification.FormsAndAnnotations -> R.string.viewer_signature_allows_annotations
        },
    )

    /** What [certificate] says, for people who compare it with what the signer told them. */
    fun certificate(certificate: X509Certificate): List<SignatureFact> {
        val subject = certificate.subjectName
        val issuer = certificate.issuerName.shown.ifEmpty { context.getString(R.string.viewer_signature_unnamed) }
        return listOfNotNull(
            subject.organization.ifEmpty { null }?.let { SignatureFact(R.string.viewer_certificate_organization, it, isGiven = true) },
            subject.email.ifEmpty { null }?.let { SignatureFact(R.string.viewer_certificate_email, it, isGiven = true) },
            if (certificate.isSelfSigned) {
                SignatureFact(R.string.viewer_certificate_issuer, context.getString(R.string.viewer_certificate_issuer_self))
            } else {
                SignatureFact(R.string.viewer_certificate_issuer, issuer, isGiven = true)
            },
            SignatureFact(R.string.viewer_certificate_from, day(certificate.notBefore)),
            SignatureFact(R.string.viewer_certificate_until, day(certificate.notAfter)),
            SignatureFact(R.string.viewer_certificate_fingerprint, fingerprint(certificate)),
        )
    }

    private fun day(date: Date): String =
        DateUtils.formatDateTime(context, date.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)

    private fun moment(epochMillis: Long): String =
        DateUtils.formatDateTime(
            context,
            epochMillis,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME
        )

    companion object {
        /** The SHA-256 of [certificate] in pairs with spaces between, so it wraps, from left to right in every language. */
        fun fingerprint(certificate: X509Certificate): String = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            .joinToString(" ", prefix = "\u2066", postfix = "\u2069") { "%02X".format(it) }
    }
}
