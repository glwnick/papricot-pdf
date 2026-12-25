// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import eu.gn33.papricot.core.engine.api.DocumentSigner
import org.bouncycastle.asn1.cms.AttributeTable
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.ess.ESSCertIDv2
import org.bouncycastle.asn1.ess.SigningCertificateV2
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder
import org.bouncycastle.cms.CMSAbsentContent
import org.bouncycastle.cms.CMSException
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator
import org.bouncycastle.cms.SignerInfoGeneratorBuilder
import org.bouncycastle.operator.DigestCalculator
import org.bouncycastle.operator.DigestCalculatorProvider
import org.bouncycastle.operator.OperatorCreationException
import org.bouncycastle.operator.RuntimeOperatorException
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.ProviderException
import java.security.interfaces.RSAPublicKey

/** The key would not sign, for the reason in [cause]: it was removed, or its owner has to unlock it first. */
class SigningFailedException(cause: Throwable) : RuntimeException("The key did not sign", cause)

/**
 * Signs documents with [identity] as PAdES baseline B-B asks (ETSI EN 319 142-1; docs/adr/0059-digital-signing.md): a
 * detached CMS signature with SHA-256, holding the certificates and the signing certificate's digest among what is signed,
 * and no time, which the document itself states. The key signs through Android, so one in its keystore stays there.
 */
class PadesSigner(private val identity: SigningIdentity) : DocumentSigner {
    /** The certificates, the signature, and room to spare for what goes around them, the issuer's name included. */
    override val maxBytes: Int = identity.chain.sumOf { it.encoded.size } +
        identity.certificate.issuerX500Principal.encoded.size + signatureBytes() + OVERHEAD_BYTES

    /** Throws [SigningFailedException] if the key does not sign. */
    override fun sign(digest: ByteArray): ByteArray = try {
        val algorithm = if (identity.certificate.publicKey is RSAPublicKey) "SHA256withRSA" else "SHA256withECDSA"
        val key = JcaContentSignerBuilder(algorithm).build(identity.key)
        val signer = SignerInfoGeneratorBuilder(KnownDigest(digest))
            .setSignedAttributeGenerator { parameters -> signedAttributes(parameters) }
            .build(key, JcaX509CertificateHolder(identity.certificate))
        val generator = CMSSignedDataGenerator()
        generator.addSignerInfoGenerator(signer)
        generator.addCertificates(JcaCertStore(identity.chain))
        generator.generate(CMSAbsentContent()).getEncoded("DER")
    } catch (e: OperatorCreationException) {
        throw SigningFailedException(e)
    } catch (e: RuntimeOperatorException) {
        throw SigningFailedException(e)
    } catch (e: CMSException) {
        throw SigningFailedException(e)
    } catch (e: GeneralSecurityException) {
        throw SigningFailedException(e)
    } catch (e: ProviderException) {
        // How Android's keystore says that it failed.
        throw SigningFailedException(e)
    }

    /** BouncyCastle's own, with the digest of the signer's certificate, and without the time, which PAdES forbids here. */
    private fun signedAttributes(parameters: Map<*, *>): AttributeTable {
        val usual = DefaultSignedAttributeTableGenerator().getAttributes(parameters)
        // SHA-256 is what the attribute means when it names no digest.
        val certificate = ESSCertIDv2(MessageDigest.getInstance("SHA-256").digest(identity.certificate.encoded))
        return usual.remove(CMSAttributes.signingTime)
            .add(PKCSObjectIdentifiers.id_aa_signingCertificateV2, SigningCertificateV2(arrayOf(certificate)))
    }

    private fun signatureBytes(): Int = when (val key = identity.certificate.publicKey) {
        is RSAPublicKey -> key.modulus.bitLength() / Byte.SIZE_BITS + 1
        else -> MAX_EC_SIGNATURE_BYTES
    }

    /** Gives [known] for the content, which only the engine has. */
    private class KnownDigest(private val known: ByteArray) : DigestCalculatorProvider {
        override fun get(algorithm: AlgorithmIdentifier): DigestCalculator = object : DigestCalculator {
            init {
                require(algorithm.algorithm == NISTObjectIdentifiers.id_sha256) { "Only SHA-256: ${algorithm.algorithm}" }
            }

            override fun getAlgorithmIdentifier(): AlgorithmIdentifier = algorithm

            override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

            override fun getDigest(): ByteArray = known.copyOf()
        }
    }

    private companion object {
        const val OVERHEAD_BYTES = 1024

        /** Two numbers of 521 bits, the largest curve's, and what is around them. */
        const val MAX_EC_SIGNATURE_BYTES = 144
    }
}
