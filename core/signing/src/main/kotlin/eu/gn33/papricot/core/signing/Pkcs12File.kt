// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.operator.InputDecryptorProvider
import org.bouncycastle.pkcs.PKCS12PfxPdu
import org.bouncycastle.pkcs.PKCS12SafeBag
import org.bouncycastle.pkcs.PKCS12SafeBagFactory
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo
import org.bouncycastle.pkcs.PKCSException
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/** What a PKCS#12 file (`.p12`, `.pfx`) holds, or why it cannot be used. */
sealed interface Pkcs12Result {
    /** A key and its chain of certificates, its own first. */
    class Opened(val key: PrivateKey, val chain: List<X509Certificate>) : Pkcs12Result

    data object WrongPassword : Pkcs12Result

    /** The bytes are no such file, or damaged. */
    data object NotPkcs12 : Pkcs12Result

    /** There is no private key with its certificate in it. */
    data object NoKey : Pkcs12Result

    /** It is protected in a way this app does not know. */
    data object Unsupported : Pkcs12Result
}

/**
 * Reads PKCS#12 files (RFC 7292). Android's own reader is older than the files today's programs write until Android 11 at
 * least, so BouncyCastle takes them apart here on every version, with its lightweight classes and no provider.
 */
object Pkcs12File {
    /** Larger than any file with a few certificates. */
    const val MAX_BYTES: Int = 1024 * 1024

    /** What [bytes] hold under [password], which is not kept. */
    fun open(bytes: ByteArray, password: CharArray): Pkcs12Result {
        val file = try {
            PKCS12PfxPdu(bytes)
        } catch (@Suppress("SwallowedException") expected: IOException) {
            return Pkcs12Result.NotPkcs12
        }
        val results = Pkcs12Password.waysToWrite(password).map { read(file, it) }
        return results.firstOrNull { it !is Pkcs12Result.WrongPassword } ?: results.first()
    }

    private fun read(file: PKCS12PfxPdu, password: Pkcs12Password): Pkcs12Result = try {
        val protection = Pkcs12Protection(password)
        val check = file.toASN1Structure().macData
        if (check != null && !protection.isRight(check, contentOf(file))) {
            Pkcs12Result.WrongPassword
        } else {
            entryOf(bagsOf(file, protection), protection)
        }
    } catch (@Suppress("SwallowedException") expected: UnsupportedProtectionException) {
        Pkcs12Result.Unsupported
    } catch (e: PKCSException) {
        // Without a check of its own, a file opened with a wrong password only fails to make sense.
        if (e.hasCause<UnsupportedProtectionException>()) Pkcs12Result.Unsupported else damagedOrWrong(file)
    } catch (@Suppress("SwallowedException") expected: IOException) {
        damagedOrWrong(file)
    } catch (@Suppress("SwallowedException") expected: GeneralSecurityException) {
        damagedOrWrong(file)
    } catch (@Suppress("SwallowedException", "TooGenericExceptionCaught") expected: RuntimeException) {
        // BouncyCastle reports structures that make no sense as whatever it stumbles on.
        damagedOrWrong(file)
    }

    /** What the check of the password covers: everything but itself. */
    private fun contentOf(file: PKCS12PfxPdu): ByteArray = ASN1OctetString.getInstance(file.toASN1Structure().authSafe.content).octets

    private fun damagedOrWrong(file: PKCS12PfxPdu) = if (file.hasMac()) Pkcs12Result.NotPkcs12 else Pkcs12Result.WrongPassword

    private inline fun <reified T : Throwable> Throwable.hasCause() = generateSequence(this) { it.cause }.take(MAX_CAUSES).any { it is T }

    private fun bagsOf(file: PKCS12PfxPdu, decryptors: InputDecryptorProvider): List<PKCS12SafeBag> = file.contentInfos.flatMap { info ->
        val bags = if (info.contentType == PKCSObjectIdentifiers.encryptedData) {
            PKCS12SafeBagFactory(info, decryptors)
        } else {
            PKCS12SafeBagFactory(info)
        }
        bags.safeBags.asList()
    }

    /** The first key in [bags] that has a certificate, with those that issued it as far as they are there. */
    private fun entryOf(bags: List<PKCS12SafeBag>, decryptors: InputDecryptorProvider): Pkcs12Result {
        val factory = CertificateFactory.getInstance("X.509")
        val values = bags.map { it.bagValue }
        val certificates = values.filterIsInstance<X509CertificateHolder>()
            .map { factory.generateCertificate(ByteArrayInputStream(it.encoded)) as X509Certificate }
        val infos = values.mapNotNull { value ->
            when (value) {
                is PKCS8EncryptedPrivateKeyInfo -> value.decryptPrivateKeyInfo(decryptors)
                is PrivateKeyInfo -> value
                else -> null
            }
        }
        val usable = infos.mapNotNull(::keyOf)
        val pair = usable.firstNotNullOfOrNull { key ->
            certificates.firstOrNull { KeyPairs.match(key, it.publicKey) }?.let { key to it }
        }
        return when {
            pair != null -> Pkcs12Result.Opened(pair.first, chainOf(pair.second, certificates))
            infos.isNotEmpty() && usable.isEmpty() -> Pkcs12Result.Unsupported
            else -> Pkcs12Result.NoKey
        }
    }

    /** [info] as a key of this device's; null for a kind that cannot sign documents here. */
    private fun keyOf(info: PrivateKeyInfo): PrivateKey? {
        val algorithm = when (info.privateKeyAlgorithm.algorithm) {
            PKCSObjectIdentifiers.rsaEncryption -> "RSA"
            X9ObjectIdentifiers.id_ecPublicKey -> "EC"
            else -> return null
        }
        val encoded = info.encoded
        try {
            return KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(encoded))
        } finally {
            encoded.fill(0)
        }
    }

    private fun chainOf(own: X509Certificate, all: List<X509Certificate>): List<X509Certificate> {
        val chain = mutableListOf(own)
        while (chain.size < SigningIdentity.MAX_CHAIN) {
            val last = chain.last()
            val issuer = all.firstOrNull { it !in chain && it.subjectX500Principal == last.issuerX500Principal && issued(it, last) }
            chain += issuer ?: break
        }
        return chain
    }

    private fun issued(issuer: X509Certificate, certificate: X509Certificate): Boolean = try {
        certificate.verify(issuer.publicKey)
        true
    } catch (@Suppress("SwallowedException") expected: GeneralSecurityException) {
        false
    }

    private const val MAX_CAUSES = 5
}
