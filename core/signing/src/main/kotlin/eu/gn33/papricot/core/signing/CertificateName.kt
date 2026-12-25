// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

/** Who a certificate names, in the parts people read; empty where it says nothing. */
data class CertificateName(val name: String, val organization: String, val email: String, val country: String) {
    /** The most telling part it has. */
    val shown: String get() = listOf(name, organization, email).firstOrNull { it.isNotEmpty() }.orEmpty()
}

val X509Certificate.subjectName: CertificateName get() = nameOf(subjectX500Principal)

val X509Certificate.issuerName: CertificateName get() = nameOf(issuerX500Principal)

/** Whether nobody vouches for the certificate but its owner. */
val X509Certificate.isSelfSigned: Boolean get() = subjectX500Principal == issuerX500Principal

private fun nameOf(principal: X500Principal): CertificateName {
    val name = X500Name.getInstance(principal.encoded)
    fun part(kind: ASN1ObjectIdentifier): String =
        name.getRDNs(kind).firstOrNull()?.let { rdn ->
            rdn.typesAndValues.firstOrNull { it.type == kind }?.let { IETFUtils.valueToString(it.value) }
        }.orEmpty().filterNot { it.isISOControl() || it in MISLEADING }.take(MAX_PART)
    return CertificateName(part(BCStyle.CN), part(BCStyle.O), part(BCStyle.EmailAddress), part(BCStyle.C))
}

/** Characters that turn the direction of the text around them, so a name could be shown as another. */
private const val MISLEADING = "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"

/** A certificate can say anything, at any length. */
private const val MAX_PART = 200
