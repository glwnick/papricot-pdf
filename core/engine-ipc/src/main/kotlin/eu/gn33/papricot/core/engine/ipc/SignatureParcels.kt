// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.SharedMemory
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId

/** Digital signatures to make as [SignatureParcel]s, each way across the binder. */
internal object SignatureParcels {
    /** [signature], which takes [maxBytes], and its picture in read-only shared memory the caller closes, if it has one. */
    fun encode(signature: NewSignature, maxBytes: Int): Pair<SignatureParcel, SharedMemory?> {
        val parcel = SignatureParcel().apply {
            when (val place = signature.place) {
                is SignaturePlace.Field -> widget = place.widget.value
                is SignaturePlace.NewField -> bounds = StampParcels.encodeBox(place.bounds)
            }
            lines = signature.look.lines.toTypedArray()
            signerName = signature.signerName
            reason = signature.reason
            location = signature.location
            this.maxBytes = maxBytes
        }
        return parcel to signature.look.picture?.let(StampParcels::shared)
    }

    /** What [parcel] and [picture] say for [page]; one of the wrong shape throws [IllegalArgumentException]. */
    fun decode(page: PageIndex, parcel: SignatureParcel, picture: SharedMemory?): NewSignature {
        val box = parcel.bounds
        return NewSignature(
            place = if (box == null) {
                SignaturePlace.Field(page, WidgetId(parcel.widget))
            } else {
                SignaturePlace.NewField(page, StampParcels.decodeBox(box))
            },
            look = SignatureAppearance(picture?.let(StampParcels::bytesOf), parcel.lines.orEmpty().asList()),
            signerName = parcel.signerName.orEmpty(),
            reason = parcel.reason.orEmpty(),
            location = parcel.location.orEmpty(),
        )
    }
}

/**
 * [signer] for the engine to call, once. What it throws stays here, as [failure]: the engine only learns that there is no
 * signature.
 */
internal class SignerStub(private val signer: DocumentSigner) : IDocumentSigner.Stub() {
    private var isAsked = false

    @Volatile
    var failure: Exception? = null
        private set

    @Synchronized
    override fun sign(digest: ByteArray?): ByteArray? = try {
        // The engine is the untrusted side: it gets one signature, for the digest of one file.
        check(!isAsked) { "Asked to sign twice" }
        isAsked = true
        require(digest?.size == DIGEST_BYTES) { "Not a SHA-256 digest" }
        signer.sign(digest).also { require(it.size in 1..signer.maxBytes) { "A signature of ${it.size} bytes" } }
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        failure = e
        null
    }

    private companion object {
        const val DIGEST_BYTES = 32
    }
}

/** The app's [signer] as the engine's session uses it; [SignerRefusedException] when there is no signature. */
internal class RemoteSigner(private val signer: IDocumentSigner, override val maxBytes: Int) : DocumentSigner {
    override fun sign(digest: ByteArray): ByteArray = signer.sign(digest) ?: throw SignerRefusedException()
}

/** The app made no signature, and knows why. */
internal class SignerRefusedException : RuntimeException("The app did not sign")
