// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SignatureAppearance

/** Why a document was not signed; it is as it was. */
enum class SigningProblem {
    /** The certificate's key would not sign. */
    KeyRefused,

    /** The document could not be written with the signature: it is damaged, too large, or the storage is full. */
    NotSigned,

    /** Another app changed the document's file since it was opened. */
    FileChanged,

    /** The file the signed document goes to could not be written. */
    NotWritten,
}

/** What a signature says and shows: [signerName], [reason] and [location] for other apps, empty for nothing, and its [look]. */
class SignatureDetails(val signerName: String, val reason: String, val location: String, val look: SignatureAppearance)

/**
 * A document open in the viewer, on its way to be signed digitally at a place chosen there (docs/adr/0061-signing-flow.md).
 * It is signed first, in private storage ([sign]), then goes where the user wants it ([saveAsFile], [saveCopy]); until
 * then nothing changes, and [forget] gives it up. Used on the main thread, one call at a time.
 */
interface DocumentToSign {
    /** The name of the document's file. */
    val name: String

    /** The size of the signature's place, in points; nothing shows where one of them is 0. */
    val width: Float
    val height: Float

    /** Whether the signed document can take the place of the document's file. */
    val canReplaceFile: Boolean

    /** Whether changes not saved yet are signed with the document. */
    val hasUnsavedChanges: Boolean

    /** How a signature that looks like [look] will show, with [zoom] pixels to a point, or null if it cannot be drawn. */
    suspend fun preview(look: SignatureAppearance, zoom: Float): RenderedPixels?

    /** Signs the document as it is now with [signer] into private storage; null once it is signed. */
    suspend fun sign(details: SignatureDetails, signer: DocumentSigner): SigningProblem?

    /** Writes the signed document over the document's file, which it takes the place of; null once it did. */
    suspend fun saveAsFile(): SigningProblem?

    /** Writes the signed document into [uri], which the user just created; null once it did. */
    suspend fun saveCopy(uri: String): SigningProblem?

    /** Removes the signed document from private storage. */
    fun forget()
}
