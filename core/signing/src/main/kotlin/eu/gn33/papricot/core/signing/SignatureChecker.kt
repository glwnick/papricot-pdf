// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.DocumentSignatureReading
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.engine.api.SignedBytes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.cert.X509Certificate
import java.time.Instant

/** What tells people about the signatures of a document, and whose certificates they trust. */
interface SignatureChecks {
    /** Checks every signature [document] has, as it is in the file; throws what the engine throws. */
    suspend fun check(document: DocumentSignatureReading): List<CheckedSignature>

    /** Trusts [certificate] from now on; throws [IOException] if that cannot be kept. */
    suspend fun trust(certificate: X509Certificate)
}

/**
 * Checks the signatures of a document (docs/adr/0062-signature-validation.md): the engine reads the file and what changed
 * in it, and the signatures themselves are read here, out of its process, as the certificates to trust are here. A
 * signature can hold anything, so whatever does not read as one is [SignatureIntegrity.Unreadable], never an error.
 */
class SignatureChecker(
    private val trust: TrustedCertificates,
    private val certificates: CertificateStore,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
) : SignatureChecks {
    override suspend fun check(document: DocumentSignatureReading): List<CheckedSignature> {
        val signatures = document.signatures()
        if (signatures.isEmpty()) return emptyList()
        val anchors = trust.anchors(certificates)
        val now = Instant.now()
        return signatures.map { signature -> checkOne(signature, anchors, now, worker, document::digestOf) }
    }

    override suspend fun trust(certificate: X509Certificate) {
        val _ = trust.add(certificate)
    }

    internal companion object {
        internal suspend fun checkOne(
            signature: DocumentSignature,
            anchors: TrustAnchors,
            now: Instant,
            worker: CoroutineDispatcher = Dispatchers.Default,
            digestOf: suspend (SignedBytes, DigestAlgorithm) -> ByteArray,
        ): CheckedSignature {
            val covered = signature.covered
            val read = withContext(worker) { readable(signature) }
                ?: return CheckedSignature(signature, SignatureIntegrity.Unreadable, chain = emptyList(), CertificateTrust.Unknown, null)
            val digest = if (covered == null) null else digestOf(covered, read.contentDigestAlgorithm)
            return withContext(worker) {
                // Without all but itself to cover, there is nothing it could be right for.
                val integrity = if (digest == null) SignatureIntegrity.Broken else read.over(digest)
                val trusted = anchors.trustIn(read.chain, now, forTimestamps = signature.format == SignatureFormat.Timestamp)
                CheckedSignature(
                    signature = signature,
                    integrity = integrity,
                    chain = read.chain,
                    trust = if (read.isOutdated && trusted.isTrusted) CertificateTrust.Outdated else trusted,
                    timestamp = if (integrity == SignatureIntegrity.Intact) read.timestamp(anchors, now) else null,
                )
            }
        }

        private fun readable(signature: DocumentSignature): CmsSignature? = when (signature.format) {
            SignatureFormat.Cms -> CmsSignature.read(signature.contents, isTimestamp = false)
            SignatureFormat.Timestamp -> CmsSignature.read(signature.contents, isTimestamp = true)
            SignatureFormat.Other -> null
        }
    }
}
