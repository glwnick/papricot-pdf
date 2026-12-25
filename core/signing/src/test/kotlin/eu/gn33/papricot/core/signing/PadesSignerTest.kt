// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.engine.TestCertificates
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.security.InvalidKeyException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Provider
import java.security.ProviderException
import java.security.PublicKey
import java.security.Security
import java.security.SignatureSpi
import java.util.Date

/** What [PadesSigner] signs with, read back; other programs check whole documents (`tools/interop/check-signed.py`). */
class PadesSignerTest {
    private val content = "The content".encodeToByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(content)

    @Test
    fun aSignatureOverAnRsaKeyIsValidAndFitsItsRoom() = checkSignature(identity(TestCertificates.RSA))

    @Test
    fun aSignatureOverAnEllipticCurveKeyIsValidAndFitsItsRoom() = checkSignature(identity(TestCertificates.EC))

    private fun checkSignature(identity: SigningIdentity) {
        val signer = PadesSigner(identity)
        val signature = signer.sign(digest)
        assertThat(signature.size).isAtMost(signer.maxBytes)

        val signed = CMSSignedData(CMSProcessableByteArray(content), signature)
        val info = signed.signerInfos.single()
        val holder = JcaX509CertificateHolder(identity.certificate)
        assertThat(info.verify(JcaSimpleSignerInfoVerifierBuilder().build(holder))).isTrue()
        val attributes = info.signedAttributes
        assertThat(attributes[PKCSObjectIdentifiers.id_aa_signingCertificateV2]).isNotNull()
        assertThat(attributes[CMSAttributes.contentType]).isNotNull()
        assertThat(attributes[CMSAttributes.messageDigest]).isNotNull()
        assertThat(attributes[CMSAttributes.signingTime]).isNull()
        val certificates = signed.certificates.getMatches(null).map { (it as X509CertificateHolder).encoded.toList() }
        assertThat(certificates).containsExactlyElementsIn(identity.chain.map { it.encoded.toList() })
    }

    @Test
    fun aKeyThatDoesNotSignSaysSo() {
        val identity = identity(TestCertificates.RSA)
        val gone = object : PrivateKey {
            override fun getAlgorithm() = "RSA"

            override fun getFormat() = null

            override fun getEncoded() = null
        }
        assertThrows(SigningFailedException::class.java) { PadesSigner(SigningIdentity(gone, identity.chain)).sign(digest) }
    }

    @Test
    fun aKeystoreThatFailsWhileSigningSaysSo() {
        val identity = identity(TestCertificates.RSA)
        val keystore = FailingKeystore()
        Security.insertProviderAt(keystore, 1)
        try {
            assertThrows(SigningFailedException::class.java) { PadesSigner(SigningIdentity(KeyInKeystore(), identity.chain)).sign(digest) }
        } finally {
            Security.removeProvider(keystore.name)
        }
    }

    /** A key only [FailingKeystore] takes, as Android's own are. */
    private class KeyInKeystore : PrivateKey {
        override fun getAlgorithm() = "RSA"

        override fun getFormat() = null

        override fun getEncoded() = null
    }

    /** Takes its key, and fails as Android's keystore does when it signs with it. */
    private class FailingKeystore : Provider("FailingKeystore", 1.0, "") {
        init {
            put("Signature.SHA256withRSA", FailingSignature::class.java.name)
        }
    }

    class FailingSignature : SignatureSpi() {
        override fun engineInitVerify(key: PublicKey) = throw InvalidKeyException("Only signs")

        override fun engineInitSign(key: PrivateKey) {
            if (key !is KeyInKeystore) throw InvalidKeyException("Not in this keystore")
        }

        override fun engineUpdate(byte: Byte) = Unit

        override fun engineUpdate(bytes: ByteArray, offset: Int, length: Int) = Unit

        override fun engineSign(): ByteArray = throw ProviderException("The keystore is gone")

        override fun engineVerify(signature: ByteArray) = false

        @Deprecated("Deprecated in Java")
        override fun engineSetParameter(name: String, value: Any) = Unit

        @Deprecated("Deprecated in Java")
        override fun engineGetParameter(name: String): Any? = null
    }

    @Test
    fun aKeyTooWeakToSignWithIsNotAccepted() {
        val weak = KeyPairGenerator.getInstance("RSA").apply { initialize(WEAK_BITS) }.generateKeyPair()
        val name = X500Name("CN=Weak")
        val builder = JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(0), Date(Long.MAX_VALUE / 2_000_000), name, weak.public)
        val holder = builder.build(JcaContentSignerBuilder("SHA256withRSA").build(weak.private))
        val certificate = JcaX509CertificateConverter().getCertificate(holder)
        assertThat(SigningIdentity.isSupported(certificate)).isFalse()
        assertThrows(IllegalArgumentException::class.java) { SigningIdentity(weak.private, listOf(certificate)) }
        assertThrows(IllegalArgumentException::class.java) { SigningIdentity(weak.private, emptyList()) }
    }

    private fun identity(asset: String): SigningIdentity {
        val (key, chain) = TestCertificates.load(File("../testing/src/main/assets", asset).inputStream())
        return SigningIdentity(key, chain)
    }

    private companion object {
        const val WEAK_BITS = 1024
    }
}
