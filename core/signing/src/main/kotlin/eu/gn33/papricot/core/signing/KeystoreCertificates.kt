// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.UUID

/**
 * Certificates whose keys are in the app's own part of Android's keystore, under names that start with [prefix]: those of
 * files are imported into it and those made here are made in it. From then on it signs with them but gives them to nobody,
 * this app included.
 */
internal class KeystoreCertificates(private val prefix: String) {
    val count: Int get() = names().size

    /** Newest first. */
    fun all(): List<SavedCertificate> = names().sortedByDescending(::numberOf).mapNotNull(::read)

    /** Takes [key] in with its [chain]; null if this app or this device cannot sign with such a key. */
    fun import(key: PrivateKey, chain: List<X509Certificate>): SavedCertificate? {
        if (!SigningIdentity.isSupported(chain.first())) return null
        val name = newName(CertificateSource.Imported)
        val protection = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .build()
        try {
            keystore().setEntry(name, KeyStore.PrivateKeyEntry(key, chain.toTypedArray()), protection)
        } catch (@Suppress("SwallowedException") expected: GeneralSecurityException) {
            // A curve or a length this device's keystore has no place for.
            return null
        }
        return checkNotNull(read(name)) { "The keystore lost a key" }
    }

    fun make(owner: CertificateOwner, now: Instant): SavedCertificate {
        val name = newName(CertificateSource.Made)
        val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN)
            .setKeySize(MADE_KEY_BITS)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .build()
        val keys = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER).run {
            initialize(spec)
            generateKeyPair()
        }
        var made = false
        try {
            // Android puts a certificate of its own on a new key; this one says who the owner is.
            keystore().setKeyEntry(name, keys.private, null, arrayOf(SelfSignedCertificate.make(owner, keys, now)))
            made = true
        } finally {
            if (!made) keystore().deleteEntry(name)
        }
        return checkNotNull(read(name)) { "The keystore lost a key" }
    }

    fun keyOf(certificate: SavedCertificate): PrivateKey? = keystore().getKey(prefix + certificate.id, null) as PrivateKey?

    fun delete(certificate: SavedCertificate) = keystore().deleteEntry(prefix + certificate.id)

    fun clear() = names().forEach { keystore().deleteEntry(it) }

    private fun names(): List<String> = keystore().aliases().asSequence().filter { it.startsWith(prefix) }.toList()

    /**
     * A name with a number above every other's, so the names tell which came last: the time the keystore has for a key is in
     * whole seconds on Android 9, and the clock may be set back.
     */
    private fun newName(source: CertificateSource): String {
        val number = (names().maxOfOrNull(::numberOf) ?: 0) + 1
        return "$prefix${source.prefix}$number$NUMBER_END${UUID.randomUUID()}"
    }

    private fun numberOf(name: String): Int {
        val id = name.removePrefix(prefix)
        val source = CertificateSource.entries.firstOrNull { id.startsWith(it.prefix) } ?: return 0
        return id.removePrefix(source.prefix).substringBefore(NUMBER_END).toIntOrNull() ?: 0
    }

    private fun read(name: String): SavedCertificate? {
        val id = name.removePrefix(prefix)
        val source = CertificateSource.entries.firstOrNull { id.startsWith(it.prefix) } ?: return null
        val chain = keystore().getCertificateChain(name).orEmpty().filterIsInstance<X509Certificate>()
        return if (chain.isEmpty()) null else SavedCertificate(id, source, chain.take(SigningIdentity.MAX_CHAIN))
    }

    private fun keystore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val MADE_KEY_BITS = 3072
        const val NUMBER_END = '.'
    }
}
