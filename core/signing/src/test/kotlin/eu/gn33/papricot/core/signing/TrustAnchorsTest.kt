// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Date

/** Whom a certificate has to come from, and be for, to be trusted (docs/adr/0062-signature-validation.md). */
class TrustAnchorsTest {
    /** [certificate] and the [keys] it is for. */
    private class Holder(val certificate: X509Certificate, val keys: KeyPair)

    private fun make(
        name: String,
        issuer: Holder? = null,
        isAuthority: Boolean = false,
        purposes: List<KeyPurposeId> = emptyList(),
    ): Holder {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(KEY_BITS) }.generateKeyPair()
        val subject = X500Name("CN=$name")
        val from = issuer?.let { X500Name(it.certificate.subjectX500Principal.name) } ?: subject
        val (start, end) = Date.from(NOW.minusSeconds(DAY)) to Date.from(NOW.plusSeconds(DAY))
        val number = BigInteger.valueOf(name.length.toLong())
        val builder = JcaX509v3CertificateBuilder(from, number, start, end, subject, keys.public)
        if (isAuthority) builder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        if (purposes.isNotEmpty()) builder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(purposes.toTypedArray()))
        val signer = JcaContentSignerBuilder("SHA256withECDSA").build((issuer?.keys ?: keys).private)
        return Holder(JcaX509CertificateConverter().getCertificate(builder.build(signer)), keys)
    }

    private fun trust(holder: Holder, system: List<Holder> = emptyList(), user: List<Holder> = emptyList()) =
        TrustAnchors(system.map { it.certificate }, user.map { it.certificate }, own = emptyList())
            .trustIn(listOf(holder.certificate), NOW)

    @Test
    fun aTrustedPersonVouchesForNobodyElse() {
        val ana = make("Ana")
        val forged = make("City Bank", issuer = ana)
        assertThat(trust(ana, user = listOf(ana))).isEqualTo(CertificateTrust.ByUser)
        assertThat(trust(forged, user = listOf(ana))).isEqualTo(CertificateTrust.Unknown)
    }

    @Test
    fun aTrustedAuthorityVouchesForWhomItCertifies() {
        val authority = make("Authority", isAuthority = true)
        val dan = make("Dan", issuer = authority)
        assertThat(trust(dan, user = listOf(authority))).isEqualTo(CertificateTrust.ByUser)
        assertThat(trust(dan, system = listOf(authority))).isEqualTo(CertificateTrust.BySystem)
    }

    @Test
    fun aCertificateForSomethingElseSignsNoDocuments() {
        val authority = make("Authority", isAuthority = true)
        val national = KeyPurposeId.getInstance(ASN1ObjectIdentifier("1.2.840.113583.1.1.5"))
        val fits = listOf(
            emptyList(),
            listOf(KeyPurposeId.id_kp_clientAuth),
            listOf(KeyPurposeId.id_kp_clientAuth, KeyPurposeId.id_kp_emailProtection),
            listOf(KeyPurposeId.id_kp_serverAuth, KeyPurposeId.anyExtendedKeyUsage),
            listOf(national),
        )
        val doesNot = listOf(
            listOf(KeyPurposeId.id_kp_serverAuth),
            // As websites' certificates often have it.
            listOf(KeyPurposeId.id_kp_serverAuth, KeyPurposeId.id_kp_clientAuth),
            listOf(KeyPurposeId.id_kp_codeSigning),
            listOf(KeyPurposeId.id_kp_timeStamping),
            listOf(KeyPurposeId.id_kp_OCSPSigning),
        )
        val cases = fits.map { it to CertificateTrust.BySystem } + doesNot.map { it to CertificateTrust.NotForSigning }
        for ((purposes, expected) in cases) {
            val holder = make("Somebody", issuer = authority, purposes = purposes)
            assertWithMessage(purposes.toString()).that(trust(holder, system = listOf(authority))).isEqualTo(expected)
        }
    }

    private companion object {
        const val KEY_BITS = 256
        const val DAY = 86_400L
        val NOW: Instant = Instant.parse("2026-12-25T00:00:00Z")
    }
}
