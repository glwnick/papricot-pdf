// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.DocumentSigning
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignatureClaims
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.WidgetId
import java.nio.ByteBuffer
import java.security.MessageDigest

/** How [FakeDocumentEngine] signs: the field holds a signature then, in a copy of the document. */
internal object FakeSigning {
    /** [document] with [signature] in its field, and the field's name. */
    fun sign(document: FakeDocument, signature: NewSignature): Pair<FakeDocument, String> {
        signature.look.picture?.let(FakeStamps::requirePicture)
        DocumentSigning.requireAllowed(document.certification, signature.place)
        val index = signature.place.page.value
        val page = document.pages[index]
        val (widgets, name) = when (val place = signature.place) {
            is SignaturePlace.Field -> {
                val widget = requireNotNull(page.widgets.firstOrNull { it.id == place.widget }) { "No widget ${place.widget} on this page" }
                require(widget.isSignable) { "The field cannot be signed" }
                page.widgets.map { if (it.id == place.widget) it.copy(isSigned = true) else it } to widget.name
            }
            is SignaturePlace.NewField -> {
                val all = document.pages.flatMap { it.widgets }
                val name = generateSequence(1) { it + 1 }.map { "Signature$it" }.first { name -> all.none { it.name == name } }
                val id = WidgetId(NEW_IDS + all.size)
                page.widgets + FormWidget(id, place.bounds, FieldKind.Signature, name, isSigned = true) to name
            }
        }
        val isNew = signature.place is SignaturePlace.NewField
        val pages = document.pages.toMutableList().also { it[index] = page.copy(widgets = widgets) }
        return document.copy(
            pages = pages,
            signatureCount = document.signatureCount + if (isNew) 1 else 0,
            signedCount = document.signedCount + 1,
        ) to name
    }

    /** [document], just signed in the field [name], holding what was [made] over [digest]. */
    fun withSignature(document: FakeDocument, name: String, signature: NewSignature, made: ByteArray, digest: ByteArray): FakeDocument {
        // Made up, but its own.
        val number = document.signatures.size + 1L
        val covered = SignedBytes(firstEnd = number, secondStart = number + 1, end = number + 2)
        val read = DocumentSignature(
            fieldName = name,
            format = SignatureFormat.Cms,
            contents = made,
            covered = covered,
            later = LaterChanges.None,
            claims = SignatureClaims(signature.signerName, signature.reason, signature.location, time = "D:20261224120000Z"),
        )
        return document.copy(signatures = document.signatures.map { it.after(LaterChanges.Forms) } + FakeSignature(read, digest))
    }

    /** What the edits that made [after] of [before] count as to its signatures. */
    fun changesBetween(before: FakeDocument, after: FakeDocument): LaterChanges {
        if (after.pages.size != before.pages.size) return LaterChanges.Other
        val fieldsAlone = after.copy(pages = after.pages.mapIndexed { i, page -> page.copy(widgets = before.pages[i].widgets) })
        return when (before) {
            after -> LaterChanges.None
            fieldsAlone -> LaterChanges.Forms
            else -> LaterChanges.Other
        }
    }

    fun digestOf(document: FakeDocument): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(document.toString().encodeToByteArray())

    /** RGBA pixels of [region], white but for a black row for each line of [look] and one for its picture, from the middle down. */
    fun preview(look: SignatureAppearance, region: PixelRegion): ByteBuffer {
        val dark = region.height / 2 until region.height / 2 + look.lines.size + if (look.picture == null) 0 else 1
        val pixels = ByteBuffer.allocate(region.width * region.height * Int.SIZE_BYTES)
        for (row in 0 until region.height) {
            // The corners stay white, as on every signature.
            repeat(region.width) { x -> pixels.putInt(if (row in dark && x > 0 && x < region.width - 1) BLACK else WHITE) }
        }
        return pixels
    }

    private const val WHITE = -1
    private const val BLACK = 0xFF

    /** Past every object number of the fixtures. */
    private const val NEW_IDS = 9_000
}

/** A signature of a [FakeDocument] as [read], over what has the SHA-256 digest [digest]. */
class FakeSignature(val read: DocumentSignature, val digest: ByteArray) {
    /** The same one once the document changed by [changes] more. */
    fun after(changes: LaterChanges): FakeSignature = FakeSignature(
        with(read) { DocumentSignature(fieldName, format, contents, covered, maxOf(later, changes), claims) },
        digest,
    )
}
