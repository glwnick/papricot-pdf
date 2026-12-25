// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/** Who a certificate the user makes for themself is for; only the [name] is needed. */
data class CertificateOwner(val name: String, val email: String = "", val organization: String = "") {
    init {
        require(name.isNotBlank()) { "A certificate is somebody's" }
        require(listOf(name, email, organization).all { it.length <= MAX_TEXT }) { "At most $MAX_TEXT characters each" }
    }

    companion object {
        /** The longest name X.509 allows. */
        const val MAX_TEXT: Int = 64
    }
}

/**
 * Certificates nobody vouches for but their owner. They show that a document did not change since it was signed, and that
 * the same person signed several, but not who that is.
 */
internal object SelfSignedCertificate {
    private const val YEARS = 5L

    /** RFC 5280 allows 20 bytes, the first bit 0. */
    private const val SERIAL_BITS = 159

    /** A certificate for the public half of [keys], signed with the other, for signing alone, valid from [now] for 5 years. */
    fun make(owner: CertificateOwner, keys: KeyPair, now: Instant): X509Certificate {
        val name = nameOf(owner)
        // A clock a little behind, on the device that checks, does not make it one from the future.
        val start = now.minusSeconds(SLACK_SECONDS)
        val end = now.atOffset(ZoneOffset.UTC).plusYears(YEARS).toInstant()
        val extensions = JcaX509ExtensionUtils()
        val holder = JcaX509v3CertificateBuilder(
            name,
            BigInteger(SERIAL_BITS, SecureRandom()),
            Date.from(start),
            Date.from(end),
            name,
            keys.public
        )
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature or KeyUsage.nonRepudiation))
            .addExtension(Extension.subjectKeyIdentifier, false, extensions.createSubjectKeyIdentifier(keys.public))
            .build(JcaContentSignerBuilder("SHA256withRSA").build(keys.private))
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(holder.encoded)) as X509Certificate
    }

    private fun nameOf(owner: CertificateOwner): X500Name = X500NameBuilder(BCStyle.INSTANCE).run {
        if (owner.organization.isNotBlank()) addRDN(BCStyle.O, owner.organization.trim())
        addRDN(BCStyle.CN, owner.name.trim())
        if (owner.email.isNotBlank()) addRDN(BCStyle.EmailAddress, owner.email.trim())
        build()
    }

    private const val SLACK_SECONDS = 3600L
}
