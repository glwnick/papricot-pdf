// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import java.io.InputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** The certificates tests sign with, made by `tools/fixtures/make_certificates.py`, as assets of this module. */
object TestCertificates {
    const val FOLDER: String = "papricot-fixtures/certificates"
    const val PASSWORD: String = "papricot"

    /** Ana Pop's, an RSA one, and Dan Stan's, on an elliptic curve, both under the tests' authorities. */
    const val RSA: String = "$FOLDER/rsa.p12"
    const val EC: String = "$FOLDER/ec.p12"

    /** The same two as older programs write such files, the only kind Android 9 reads by itself. */
    const val LEGACY: String = "$FOLDER/legacy.p12"
    const val EC_LEGACY: String = "$FOLDER/ec-legacy.p12"

    /** Ana Pop's as programs of the 1990s wrote them, and without a check of the password. */
    const val OLDEST: String = "$FOLDER/oldest.p12"
    const val BARE: String = "$FOLDER/bare.p12"

    /** One whose time ran out in 2021. */
    const val EXPIRED: String = "$FOLDER/expired.p12"

    /** The key in the PKCS#12 file [stream], which is closed, and its chain of certificates, its own first. */
    fun load(stream: InputStream): Pair<PrivateKey, List<X509Certificate>> {
        val store = KeyStore.getInstance("PKCS12")
        stream.use { store.load(it, PASSWORD.toCharArray()) }
        val alias = store.aliases().asSequence().first(store::isKeyEntry)
        val key = store.getKey(alias, PASSWORD.toCharArray()) as PrivateKey
        return key to store.getCertificateChain(alias).map { it as X509Certificate }
    }
}
