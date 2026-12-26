// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.system.Os
import com.artifex.mupdf.fitz.Context
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.NewDocument
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.engine.api.openUninterruptibly
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.XfaForm
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * [DocumentEngine] backed by MuPDF, running in the calling process.
 *
 * In the app it runs only inside the isolated engine process (`:core:engine-ipc`), never in the UI process.
 * It opens PDF files only: MuPDF can read other formats, but those are added deliberately in a later phase.
 * Sessions it returns are [MuPdfSession]s.
 */
class MuPdfDocumentEngine(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scriptLimit: ScriptLimit = { it() },
) : DocumentEngine {
    override suspend fun open(source: DocumentSource, password: DocumentPassword?): OpenResult {
        currentCoroutineContext().ensureActive()
        // Parsing cannot be interrupted, and a session created after cancellation must not leak.
        return openUninterruptibly(dispatcher, close = { (it as? OpenResult.Opened)?.session?.close() }) { openBlocking(source, password) }
    }

    override suspend fun create(target: WritableDocumentFile): NewDocument {
        currentCoroutineContext().ensureActive()
        return openUninterruptibly(dispatcher, close = NewDocument::close) { writing { MuPdfNewDocument(target, dispatcher) } }
    }

    private fun openBlocking(source: DocumentSource, password: DocumentPassword?): OpenResult {
        val stream = SourceInputStream(source)
        val document = try {
            Document.openDocument(stream, PDF_MAGIC)
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            return OpenResult.Failed(if (stream.readFailed) OpenFailure.ReadError else OpenFailure.Unreadable)
        }
        var result: OpenResult = OpenResult.Failed(OpenFailure.Unreadable)
        try {
            result = refusal(document, password) ?: session(document, password, source)
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            result = OpenResult.Failed(if (stream.readFailed) OpenFailure.ReadError else OpenFailure.Unreadable)
        } finally {
            if (result !is OpenResult.Opened) document.destroy()
        }
        return result
    }

    /** Why [document] cannot be opened with [password], or null if it can. */
    private fun refusal(document: Document, password: DocumentPassword?): OpenResult? = when {
        !document.isPDF -> OpenResult.Failed(OpenFailure.Unreadable)
        !document.needsPassword() -> null
        password == null -> OpenResult.PasswordRequired
        !document.authenticatePassword(password.value) -> OpenResult.IncorrectPassword
        else -> null
    }

    private fun session(document: Document, password: DocumentPassword?, source: DocumentSource): OpenResult {
        val pageCount = document.countPages()
        if (pageCount < 1) return OpenResult.Failed(OpenFailure.Unreadable)
        val metadata = readMetadata(document)
        // Asked last: MuPDF repairs a file when it first meets the damage, which may be while counting pages.
        val repaired = (document as? PDFDocument)?.wasRepaired() == true
        val savedInFull = repaired || DocumentWriter.hasBytesBeforeHeader(source)
        val fields = fieldCountsOf(document)
        val info = DocumentInfo(
            pageCount,
            metadata,
            repaired,
            versionOf(document),
            securityOf(document),
            fields.signatures,
            savedInFull,
            fields.fillable,
            xfaOf(document, fields),
            fields.signable,
            fields.signed,
            fields.certification,
        )
        return OpenResult.Opened(MuPdfSession(document, info, source, dispatcher, password = password, scriptLimit = scriptLimit))
    }

    /** The widgets of the document's form; none where the form cannot be read, which then has no usable fields either. */
    private fun fieldCountsOf(document: Document): FieldCounts = try {
        (document as? PDFDocument)?.let(FormFields::count) ?: FieldCounts()
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        FieldCounts()
    }

    /** The document's XFA form; none where the form cannot be read. */
    private fun xfaOf(document: Document, fields: FieldCounts): XfaForm = try {
        (document as? PDFDocument)?.let { XfaForms.kindOf(it, fields.fillable) } ?: XfaForm.None
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        XfaForm.None
    }

    private fun readMetadata(document: Document): DocumentMetadata {
        fun field(key: String): String? = document.getMetaData(key)?.takeIf { it.isNotBlank() }
        return DocumentMetadata(
            title = field(Document.META_INFO_TITLE),
            author = field(Document.META_INFO_AUTHOR),
            subject = field(Document.META_INFO_SUBJECT),
            keywords = field(Document.META_INFO_KEYWORDS),
            creator = field(Document.META_INFO_CREATOR),
            producer = field(Document.META_INFO_PRODUCER),
            creationDate = field(Document.META_INFO_CREATIONDATE),
            modificationDate = field(Document.META_INFO_MODIFICATIONDATE),
        )
    }

    companion object {
        /** Set once MuPDF's context exists here, so emptying its store never loads the library for that. */
        @Volatile
        private var loaded = false

        /**
         * Loads MuPDF's native library and sets up its context, which otherwise happens on the first open.
         * Idempotent and thread-safe (the JVM initializes a class once).
         *
         * MuPDF keeps what it decoded (images, fonts) in a store for reuse, 256 MB at most by default; [storeBytes]
         * limits it instead. MuPDF reads the limit once, when its context is made (`FZ_JAVA_STORE_SIZE` in
         * `platform/java/jni/context.c`), so a limit given after the first load has no effect.
         */
        fun loadNativeLibrary(storeBytes: Long? = null) {
            if (storeBytes != null && !loaded) Os.setenv(STORE_SIZE_VARIABLE, storeBytes.toString(), true)
            Context.init()
            loaded = true
        }

        /**
         * Gives back memory MuPDF keeps only for reuse: all of it with [everything], otherwise half. Safe while
         * documents render: what they use stays theirs. Nothing to do before MuPDF is loaded.
         */
        fun trimStore(everything: Boolean) {
            if (!loaded) return
            if (everything) Context.emptyStore() else Context.shrinkStore(HALF).let { }
        }

        private const val STORE_SIZE_VARIABLE = "FZ_JAVA_STORE_SIZE"
        private const val HALF = 50
    }
}

/** What MuPDF is told a document is: Papricot opens PDF files only. */
internal const val PDF_MAGIC = "application/pdf"
