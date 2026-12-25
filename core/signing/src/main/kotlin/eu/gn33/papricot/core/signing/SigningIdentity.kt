// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey

/**
 * What a document is signed with (docs/adr/0059-digital-signing.md): the [chain] of certificates, the signer's own first,
 * each followed by the one that issued it as far as they are known, and the private [key] of the first. The key may be one
 * that never leaves Android's keystore.
 */
class SigningIdentity(val key: PrivateKey, val chain: List<X509Certificate>) {
    init {
        require(chain.size in 1..MAX_CHAIN) { "A chain has 1 to $MAX_CHAIN certificates: ${chain.size}" }
        require(isSupported(chain.first())) { "Keys of kind ${chain.first().publicKey.algorithm} cannot sign here" }
    }

    val certificate: X509Certificate get() = chain.first()

    override fun toString(): String = "SigningIdentity(${certificate.subjectX500Principal})"

    companion object {
        /** Longer chains than any authority's. */
        const val MAX_CHAIN: Int = 10

        private const val MIN_RSA_BITS = 2048
        private const val MIN_EC_BITS = 256

        /** Whether documents can be signed with the key of [certificate]: an RSA or elliptic curve key that is not weak. */
        fun isSupported(certificate: X509Certificate): Boolean = when (val key = certificate.publicKey) {
            is RSAPublicKey -> key.modulus.bitLength() >= MIN_RSA_BITS
            is ECPublicKey -> key.params.order.bitLength() >= MIN_EC_BITS
            else -> false
        }
    }
}
