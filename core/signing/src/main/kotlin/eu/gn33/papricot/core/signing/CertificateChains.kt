// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import java.security.GeneralSecurityException
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.CertificateParsingException
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Date

/** Puts certificates in the order in which each vouches for the one before it. */
internal object CertificateChains {
    /** [first], then who issued it among [others], and so on, as far as they are there. Each is used once, so there is an end. */
    fun from(first: X509Certificate, others: List<X509Certificate>): List<X509Certificate> {
        val left = others.toMutableList().also { it.remove(first) }
        val chain = mutableListOf(first)
        while (chain.size < SigningIdentity.MAX_CHAIN && !chain.last().isSelfSigned) {
            val issuer = left.firstOrNull { chain.last().isIssuedBy(it) } ?: break
            left.remove(issuer)
            chain += issuer
        }
        return chain
    }

    /** Whether [issuer] signed this certificate. */
    fun X509Certificate.isIssuedBy(issuer: X509Certificate): Boolean = issuerX500Principal == issuer.subjectX500Principal && try {
        verify(issuer.publicKey)
        true
    } catch (@Suppress("SwallowedException") expected: GeneralSecurityException) {
        false
    }
}

/**
 * The certificates trusted: [system]'s and the [user]'s, which may be a signer's own, and the user's [own]. The user's vouch for
 * others only if they are an authority's, or whoever has the key of one person's could sign in any name.
 */
internal class TrustAnchors(
    private val system: List<X509Certificate>,
    private val user: List<X509Certificate>,
    private val own: List<X509Certificate>,
) {
    /** Whether the first certificate of [chain] is trusted at the time [now], to sign documents or [forTimestamps]. */
    fun trustIn(chain: List<X509Certificate>, now: Instant, forTimestamps: Boolean = false): CertificateTrust {
        val certificate = chain.first()
        val date = Date.from(now)
        return when {
            date.after(certificate.notAfter) -> CertificateTrust.Expired
            date.before(certificate.notBefore) -> CertificateTrust.NotYetValid
            !isFor(certificate, forTimestamps) -> CertificateTrust.NotForSigning
            certificate in own -> CertificateTrust.Own
            certificate in user || leadsTo(user.filter { it.isAuthority }, chain, date) -> CertificateTrust.ByUser
            leadsTo(system, chain, date) -> CertificateTrust.BySystem
            else -> CertificateTrust.Unknown
        }
    }

    /** Whether the certificate may sign documents, or timestamps, as far as it says what it is for. */
    private fun isFor(certificate: X509Certificate, timestamps: Boolean): Boolean {
        val usage = certificate.keyUsage
        val signs = usage == null || usage[DIGITAL_SIGNATURE] || usage[NON_REPUDIATION]
        val purposes = try {
            certificate.extendedKeyUsage.orEmpty()
        } catch (@Suppress("SwallowedException") expected: CertificateParsingException) {
            // It says what it is for, and nobody can tell what.
            return false
        }
        return signs && if (timestamps) TIMESTAMPING in purposes else purposes.isEmpty() || purposes.any { it !in elsewhereIn(purposes) }
    }

    /**
     * The purposes that are not to sign documents. A website's certificate often names the one of a client's too, which alone
     * is what some people's certificates have.
     */
    private fun elsewhereIn(purposes: List<String>): Set<String> = if (SERVER in purposes) ELSEWHERE + CLIENT else ELSEWHERE

    private val X509Certificate.isAuthority: Boolean get() = basicConstraints >= 0

    /** Whether one of [anchors] vouches for the first of [chain], through those after it, as RFC 5280 has it. */
    private fun leadsTo(anchors: List<X509Certificate>, chain: List<X509Certificate>, date: Date): Boolean {
        val byName = anchors.groupBy { it.subjectX500Principal }
        return chain.indices.any { last ->
            byName[chain[last].issuerX500Principal].orEmpty().any { anchor -> isValid(chain.subList(0, last + 1), anchor, date) }
        }
    }

    private fun isValid(path: List<X509Certificate>, anchor: X509Certificate, date: Date): Boolean = try {
        val parameters = PKIXParameters(setOf(TrustAnchor(anchor, null)))
        // Asking whether a certificate was revoked takes the network, which this app never uses.
        parameters.isRevocationEnabled = false
        parameters.date = date
        val _ = CertPathValidator.getInstance("PKIX").validate(CertificateFactory.getInstance("X.509").generateCertPath(path), parameters)
        !date.after(anchor.notAfter)
    } catch (@Suppress("SwallowedException") expected: GeneralSecurityException) {
        false
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") expected: RuntimeException) {
        // A certificate can hold anything, which Android's providers do not always say in their own words.
        false
    }

    private companion object {
        // Places in X509Certificate.getKeyUsage.
        const val DIGITAL_SIGNATURE = 0
        const val NON_REPUDIATION = 1
        const val SERVER = "1.3.6.1.5.5.7.3.1"
        const val CLIENT = "1.3.6.1.5.5.7.3.2"
        const val CODE = "1.3.6.1.5.5.7.3.3"
        const val TIMESTAMPING = "1.3.6.1.5.5.7.3.8"
        const val OCSP = "1.3.6.1.5.5.7.3.9"
        val ELSEWHERE = setOf(SERVER, CODE, TIMESTAMPING, OCSP)
    }
}
