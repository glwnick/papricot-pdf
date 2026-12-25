// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1InputStream
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.cms.Attribute
import org.bouncycastle.asn1.cms.AttributeTable
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.cms.ContentInfo
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers
import org.bouncycastle.asn1.ess.SigningCertificate
import org.bouncycastle.asn1.ess.SigningCertificateV2
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.oiw.OIWObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.RSASSAPSSparams
import org.bouncycastle.asn1.tsp.TSTInfo
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.DigestInfo
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSTypedData
import org.bouncycastle.cms.SignerInformation
import java.io.ByteArrayInputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.Signature
import java.security.SignatureException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.time.Instant

/**
 * A CMS signature as a PDF holds it (RFC 5652): by one [signer], with its certificate and those that vouch for it
 * ([chain], as far as they are in it). One that [isTimestamp] signs a time and the digest of what it was given for, and
 * others the document's own digest.
 */
internal class CmsSignature private constructor(
    private val signer: SignerInformation,
    private val content: CMSTypedData?,
    private val digest: DigestAlgorithm,
    val chain: List<X509Certificate>,
    private val time: TSTInfo?,
) {
    /** What the engine digests the document with. */
    val contentDigestAlgorithm: DigestAlgorithm =
        if (time == null) digest else checkNotNull(digestNamed(time.messageImprint.hashAlgorithm.algorithm))

    /** Whether it is made with something that can be forged today. */
    val isOutdated: Boolean get() {
        val key = chain.first().publicKey
        val isShort = key is RSAPublicKey && key.modulus.bitLength() < MIN_RSA_BITS
        return isShort || DigestAlgorithm.Sha1 in listOf(digest, contentDigestAlgorithm)
    }

    /** Whether it is a right signature over what has the digest [documentDigest], as far as this device can tell. */
    fun over(documentDigest: ByteArray): SignatureIntegrity = given(SignatureIntegrity.Unreadable) {
        try {
            val isRight = if (time == null) {
                isRight(documentDigest)
            } else {
                val signed = content?.content as? ByteArray
                time.messageImprint.hashedMessage.contentEquals(documentDigest) && signed != null &&
                    isRight(MessageDigest.getInstance(digest.javaName).digest(signed))
            }
            if (isRight) SignatureIntegrity.Intact else SignatureIntegrity.Broken
        } catch (@Suppress("SwallowedException") expected: SignatureException) {
            // What stands for the signature cannot be one by that key.
            SignatureIntegrity.Broken
        }
    }

    private fun isRight(contentDigest: ByteArray): Boolean {
        val attributes = signer.signedAttributes ?: return verifies(contentDigest, isDigest = true)
        return attributes.digest()?.contentEquals(contentDigest) == true && attributes.namesSigner() &&
            verifies(signer.encodedSignedAttributes, isDigest = false)
    }

    private fun AttributeTable.digest(): ByteArray? = (only(CMSAttributes.messageDigest) as? ASN1OctetString)?.octets

    /** The one value of an attribute that is there once. */
    private fun AttributeTable.only(kind: ASN1ObjectIdentifier): ASN1Encodable? =
        getAll(kind).takeIf { it.size() == 1 }?.let { it[0] as Attribute }
            ?.attrValues?.takeIf { it.size() == 1 }?.getObjectAt(0)

    /** Whether the signing certificate it names, if it names one, is the signer's, so another with the same name is not taken for it. */
    private fun AttributeTable.namesSigner(): Boolean {
        val encoded = chain.first().encoded
        val newer = this[PKCSObjectIdentifiers.id_aa_signingCertificateV2]?.let {
            SigningCertificateV2.getInstance(
                it.attrValues.getObjectAt(0)
            )
        }
        val older = this[PKCSObjectIdentifiers.id_aa_signingCertificate]?.let {
            SigningCertificate.getInstance(
                it.attrValues.getObjectAt(0)
            )
        }
        val isNewer = newer == null || newer.certs.first().let { named ->
            val algorithm = digestNamed(named.hashAlgorithm.algorithm)
            algorithm != null && MessageDigest.getInstance(algorithm.javaName).digest(encoded).contentEquals(named.certHash)
        }
        return isNewer && (older == null || MessageDigest.getInstance("SHA-1").digest(encoded).contentEquals(older.certs.first().certHash))
    }

    /** Whether the signer's key made the signature over [signed], or over what has the digest [signed] if it [isDigest]. */
    private fun verifies(signed: ByteArray, isDigest: Boolean): Boolean {
        val key = chain.first().publicKey
        val kind = ASN1ObjectIdentifier(signer.encryptionAlgOID)
        val by = digest.javaName.replace("-", "")
        val signature = when (kind) {
            PKCSObjectIdentifiers.id_RSASSA_PSS -> if (isDigest) null else pss()
            in ED_KINDS -> if (isDigest) null else Signature.getInstance("Ed25519")
            else -> Signature.getInstance((if (isDigest) "NONE" else by) + if (key is RSAPublicKey) "withRSA" else "withECDSA")
        } ?: throw GeneralSecurityException("Not a way to sign known here: $kind")
        signature.initVerify(key)
        val isRsaDigest = isDigest && key is RSAPublicKey
        signature.update(if (isRsaDigest) DigestInfo(signer.digestAlgorithmID, signed).encoded else signed)
        return signature.verify(signer.signature)
    }

    private fun pss(): Signature? {
        val asked = RSASSAPSSparams.getInstance(
            AlgorithmIdentifier.getInstance(signer.toASN1Structure().digestEncryptionAlgorithm).parameters
        )
        val digest = digestNamed(asked.hashAlgorithm.algorithm)?.javaName ?: return null
        val mask = digestNamed(AlgorithmIdentifier.getInstance(asked.maskGenAlgorithm.parameters).algorithm)?.javaName ?: return null
        val spec = PSSParameterSpec(digest, "MGF1", MGF1ParameterSpec(mask), asked.saltLength.intValueExact(), 1)
        return listOf("RSASSA-PSS", digest.replace("-", "") + "withRSA/PSS").firstNotNullOfOrNull { name ->
            // Android has the second name, and other Java machines the first.
            given(null) { Signature.getInstance(name).apply { setParameter(spec) } }
        }
    }

    /** When it was made as a timestamp service states, if it has a statement that is right: its own time, or that of one made for it. */
    fun timestamp(anchors: TrustAnchors, now: Instant): Timestamp? = given(null) {
        if (time != null) return@given stated(anchors, now)
        val token = signer.unsignedAttributes?.only(PKCSObjectIdentifiers.id_aa_signatureTimeStampToken) ?: return@given null
        val made = read(token.toASN1Primitive().encoded, isTimestamp = true) ?: return@given null
        val digest = MessageDigest.getInstance(made.contentDigestAlgorithm.javaName).digest(signer.signature)
        if (made.over(digest) == SignatureIntegrity.Intact) made.stated(anchors, now) else null
    }

    private fun stated(anchors: TrustAnchors, now: Instant): Timestamp {
        val trust = anchors.trustIn(chain, now, forTimestamps = true)
        return Timestamp(
            checkNotNull(time).genTime.date.toInstant(),
            chain.first(),
            if (isOutdated && trust.isTrusted) CertificateTrust.Outdated else trust
        )
    }

    companion object {
        private const val MIN_RSA_BITS = 1024

        /** More than any real signature has. */
        private const val MAX_CERTIFICATES = 64
        private val ED_KINDS = setOf(EdECObjectIdentifiers.id_Ed25519)
        private val DIGESTS = mapOf(
            OIWObjectIdentifiers.idSHA1 to DigestAlgorithm.Sha1,
            NISTObjectIdentifiers.id_sha224 to DigestAlgorithm.Sha224,
            NISTObjectIdentifiers.id_sha256 to DigestAlgorithm.Sha256,
            NISTObjectIdentifiers.id_sha384 to DigestAlgorithm.Sha384,
            NISTObjectIdentifiers.id_sha512 to DigestAlgorithm.Sha512,
        )

        private fun digestNamed(name: ASN1ObjectIdentifier): DigestAlgorithm? = DIGESTS[name]

        /** The digest a way to sign names by itself, which has to be the one said. */
        private val SIGNED_WITH = mapOf(
            PKCSObjectIdentifiers.sha1WithRSAEncryption to DigestAlgorithm.Sha1,
            PKCSObjectIdentifiers.sha224WithRSAEncryption to DigestAlgorithm.Sha224,
            PKCSObjectIdentifiers.sha256WithRSAEncryption to DigestAlgorithm.Sha256,
            PKCSObjectIdentifiers.sha384WithRSAEncryption to DigestAlgorithm.Sha384,
            PKCSObjectIdentifiers.sha512WithRSAEncryption to DigestAlgorithm.Sha512,
            X9ObjectIdentifiers.ecdsa_with_SHA1 to DigestAlgorithm.Sha1,
            X9ObjectIdentifiers.ecdsa_with_SHA224 to DigestAlgorithm.Sha224,
            X9ObjectIdentifiers.ecdsa_with_SHA256 to DigestAlgorithm.Sha256,
            X9ObjectIdentifiers.ecdsa_with_SHA384 to DigestAlgorithm.Sha384,
            X9ObjectIdentifiers.ecdsa_with_SHA512 to DigestAlgorithm.Sha512,
        )

        /** The signature in [contents], which may go on after it; null if there is none this app can check. */
        fun read(contents: ByteArray, isTimestamp: Boolean): CmsSignature? = given(null) {
            // Only its first object counts: the room left after it is filled with zeros.
            val data = CMSSignedData(ContentInfo.getInstance(ASN1InputStream(contents, true).use { it.readObject() }))
            val signer = data.signerInfos.signers.singleOrNull() ?: return@given null
            val digest = digestNamed(signer.digestAlgorithmID.algorithm) ?: return@given null
            // A way to sign may name its digest too, which then is the same.
            val isAlike = SIGNED_WITH[ASN1ObjectIdentifier(signer.encryptionAlgOID)].let { it == null || it == digest }
            val holders = data.certificates.getMatches(null).take(MAX_CERTIFICATES)
            val own = holders.firstOrNull { signer.sid.match(it) } ?: return@given null
            val time = if (isTimestamp) TSTInfo.getInstance(data.signedContent.content as ByteArray) else null
            val isKnown = time == null || digestNamed(time.messageImprint.hashAlgorithm.algorithm) != null
            val type = signer.signedAttributes?.get(CMSAttributes.contentType)?.attrValues?.getObjectAt(0)
            val isTyped = type == null || type == ASN1ObjectIdentifier(data.signedContentTypeOID)
            if (!isAlike || !isKnown || !isTyped) return@given null
            val chain = CertificateChains.from(certificateOf(own), holders.map(::certificateOf))
            CmsSignature(signer, data.signedContent, digest, chain, time)
        }

        private fun certificateOf(holder: X509CertificateHolder): X509Certificate =
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(holder.encoded)) as X509Certificate

        /** What [read] gets, or [otherwise] where what it reads, which can be anything, makes the libraries give up. */
        private inline fun <T> given(otherwise: T, read: () -> T): T = try {
            read()
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") expected: Exception) {
            otherwise
        } catch (@Suppress("SwallowedException") expected: StackOverflowError) {
            // Objects within objects without end.
            otherwise
        }
    }
}
