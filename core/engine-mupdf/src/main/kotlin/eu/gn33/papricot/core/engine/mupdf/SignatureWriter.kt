// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.FitzInputStream
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import com.artifex.mupdf.fitz.PKCS7DistinguishedName
import com.artifex.mupdf.fitz.PKCS7Signer
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.DocumentSigning
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.SignReport
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import java.io.IOException
import java.security.MessageDigest

/** The holder of the key failed or refused to sign, for the reason it gave. */
internal class SignerException(override val cause: RuntimeException) : RuntimeException(cause)

/**
 * Signs what [DocumentWriter] wrote into a file (docs/adr/0059-digital-signing.md): opens it as a document of its own,
 * fills a signature field in, and appends that to the same file, so the bytes before it stay as they are. MuPDF leaves room
 * for the signature, says which bytes it covers and has them signed while it saves. Under the document lock of the session,
 * whose own document is never touched.
 */
internal class SignatureWriter(private val document: PDFDocument, private val target: WritableDocumentFile) {
    /**
     * Signs [document], just opened from [target], and checks what was written as [reopen] opens it. Throws as
     * [DocumentSigning.sign] does, but what [signer] threw as the cause of a [SignerException], and MuPDF's own
     * [RuntimeException] or an [IOException] where writing fails.
     */
    fun sign(signature: NewSignature, signer: DocumentSigner, reopen: () -> PDFDocument): SignReport {
        check(document.canBeSavedIncrementally()) { "The document cannot be appended to" }
        val room = signer.maxBytes
        require(room in 1..DocumentSigner.MAX_SIGNATURE_BYTES) { "No room for a signature of $room bytes" }
        // What the signature adds besides itself is small, but MuPDF writes the places of its bytes as 32-bit numbers.
        check(target.size + SPARE_BYTES <= DocumentSigning.MAX_SIGNED_BYTES) { "The document is too large to be signed" }
        DanglingReferences(document).reserve()
        readyForm()
        val delegate = SigningDelegate(signature.signerName, signer)
        val (id, name) = signedField(signature, delegate)
        val stream = WritableFileStream(target, kept = target.size)
        try {
            document.save(stream, "incremental")
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            // MuPDF passes on what the signer threw, or says only that something failed.
            throw delegate.failure?.let(::SignerException) ?: e
        }
        if (stream.writeFailed) throw IOException("Cannot write ${target.name}")
        target.sync()
        val digest = checkNotNull(delegate.digest) { "Nothing was signed" }
        val signed = reopen()
        try {
            SignedFile(target).check(signed, signature.place.page.value, id, digest, checkNotNull(delegate.signature))
        } finally {
            signed.destroy()
        }
        return SignReport(name, target.size)
    }

    /**
     * Makes the form of a document not signed yet one that stays as signed: its fields are drawn into the file if it asks
     * apps to draw them, and its XFA version, where apps would look for the signature in vain, goes.
     */
    private fun readyForm() {
        var loaded: Pair<Int, PDFPage>? = null
        val pageAt = { index: Int ->
            loaded?.takeIf { it.first == index }?.second ?: run {
                loaded?.second?.destroy()
                loaded = null
                (document.loadPage(index) as PDFPage).also { loaded = index to it }
            }
        }
        try {
            val _ = AskedDrawings.writeIfAsked(document, document.countPages(), pageAt, emptyList())
        } finally {
            loaded?.second?.destroy()
        }
        XfaForms.dropToSign(document)
    }

    /** Fills in the field [signature] goes in, or makes it, and returns its widget's id and its full name. */
    private fun signedField(signature: NewSignature, signer: PKCS7Signer): Pair<Int, String> {
        val page = document.loadPage(signature.place.page.value) as PDFPage
        try {
            val place = signature.place
            if (place is SignaturePlace.Field) {
                return page.withWidgets { widgets ->
                    val widget = widgets.firstOrNull { PageForm.idOf(it) == place.widget }
                    requireNotNull(widget) { "No widget ${place.widget} on this page" }
                    require(widget.fieldType == PDFWidget.TYPE_SIGNATURE) { "Not a signature field" }
                    require(!widget.isSigned) { "The field is signed already" }
                    require(widget.fieldFlags and PDFWidget.FIELD_IS_READ_ONLY == 0) { "The field is read-only" }
                    fill(widget, signature, signer)
                }
            }
            val widget = page.createSignature()
            try {
                val origin = page.bounds
                widget.rect = (place as SignaturePlace.NewField).bounds.toFitz(origin)
                // MuPDF has a new field lock every other, so that nobody else could fill in or sign the document after.
                widget.getObject().using { it.forget("Lock") }
                return fill(widget, signature, signer)
            } finally {
                widget.destroy()
            }
        } finally {
            page.destroy()
        }
    }

    private fun fill(widget: PDFWidget, signature: NewSignature, signer: PKCS7Signer): Pair<Int, String> {
        widget.getObject().using { field -> prepare(widget, field, signature) }
        // MuPDF draws nothing itself with neither flags nor texts. Nothing may change after this: it would not be signed.
        val signed = widget.sign(signer, 0, null, null, null)
        check(signed) { "MuPDF did not sign the field" }
        return widget.getObject().using { it.asIndirect() } to widget.name.orEmpty()
    }

    /**
     * Leaves in [field] what the signature has besides what MuPDF writes, which `signature_extras.c` moves into place while
     * MuPDF signs: its look, that it is a PAdES signature (ETSI EN 319 142-1), and who signed, why and where.
     */
    private fun prepare(widget: PDFWidget, field: PDFObject, signature: NewSignature) {
        document.newDictionary().using { extras ->
            document.newDictionary().using { value ->
                document.newName("ETSI.CAdES.detached").using { value.put("SubFilter", it) }
                val texts = listOf("Name" to signature.signerName, "Reason" to signature.reason, "Location" to signature.location)
                for ((key, text) in texts) if (text.isNotEmpty()) value.put(key, text)
                extras.put("Value", value)
            }
            if (draw(widget, signature)) {
                field.get(LOOK).using { extras.put(LOOK, it) }
                // Or MuPDF would write its own, empty, over this one.
                field.forget(LOOK)
            }
            field.put(EXTRAS, extras)
        }
    }

    /** Draws the signature's look over its widget; returns false for a field without an area, which is signed out of sight. */
    private fun draw(widget: PDFAnnotation, signature: NewSignature): Boolean {
        val rect = widget.rect
        val width = rect.x1 - rect.x0
        val height = rect.y1 - rect.y0
        if (width < SignaturePlace.MIN_SIDE || height < SignaturePlace.MIN_SIDE) return false
        val look = DigitalSignatureLook.draw(signature.look, width, height)
        try {
            widget.setAppearance(look)
        } finally {
            look.destroy()
        }
        widget.getObject().using { StampPictures(document).compress(it) }
        return true
    }

    /**
     * What MuPDF asks to sign, for [signer]. It lives as long as MuPDF's binding keeps it, which may be longer than the
     * signing, so it holds nothing but the outcome.
     */
    private class SigningDelegate(private val signerName: String, signer: DocumentSigner) : PKCS7Signer() {
        private val room = signer.maxBytes
        private var signer: DocumentSigner? = signer

        /** What was signed, and with what. */
        var digest: ByteArray? = null
            private set
        var signature: ByteArray? = null
            private set
        var failure: RuntimeException? = null
            private set

        override fun name(): PKCS7DistinguishedName = PKCS7DistinguishedName().apply { cn = signerName }

        override fun maxDigest(): Int = room

        override fun sign(stream: FitzInputStream): ByteArray {
            try {
                val hashed = digestOf { stream.read(it, 0, it.size) }
                val made = checkNotNull(signer) { "Signed once already" }.sign(hashed)
                require(made.size in 1..room) { "A signature of ${made.size} bytes in room for $room" }
                digest = hashed
                signature = made
                return made
            } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                failure = e
                throw e
            } finally {
                signer = null
                stream.destroy()
            }
        }
    }

    internal companion object {
        const val VALUE = "V"
        private const val LOOK = "AP"

        /** The key `signature_extras.c` looks for. */
        private const val EXTRAS = "PapricotSigning"

        /** Room for what a signature adds: itself in hexadecimal, its look, and the objects around it. */
        private const val SPARE_BYTES = 32L * 1024 * 1024
        private const val BUFFER_BYTES = 64 * 1024

        /** The SHA-256 digest of what [read] puts into the buffer it is given, until it returns no more. */
        inline fun digestOf(read: (ByteArray) -> Int): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val count = read(buffer)
                if (count <= 0) return digest.digest()
                digest.update(buffer, 0, count)
            }
        }
    }
}
