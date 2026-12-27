// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.PDFDocument
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.testing.engine.RedactDocument
import eu.gn33.papricot.core.testing.engine.RedactionContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** The contract for redacting against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfRedactionTest : RedactionContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun smokeSource(): DocumentSource = context.assetSource(SmokeDocument.ASSET)

    override fun redactSource(): DocumentSource = context.assetSource(RedactDocument.ASSET)

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    /** Also not in one that only something nobody reads refers to, as a save keeps those. */
    @Test
    fun noObjectOfTheSavedFileHoldsWhatWasMarked() = runBlocking<Unit> {
        val file = File.createTempFile("redacted-", ".pdf", instrumentation.targetContext.cacheDir)
        try {
            MuPdfDocumentEngine().openOrFail(redactSource()).use { session ->
                val _ = session.edit(DocumentEdit.ApplyRedactions(titles = true))
                val access = RandomAccessFile(file, "rw")
                val _ = session.save(FileDescriptorFile(file.name, access.fd, access))
            }
            val document = PDFDocument.openDocument(file.absolutePath) as PDFDocument
            try {
                for (number in 1 until document.countObjects()) {
                    val one = document.newIndirect(number, 0)
                    assertWithMessage("$number").that(one.resolve().toString(true).orEmpty()).doesNotContain(RedactDocument.MARK)
                    if (!one.isStream) continue
                    val content = one.readStream().toString(Charsets.ISO_8859_1)
                    assertWithMessage("stream $number").that(content).doesNotContain(RedactDocument.MARK)
                }
            } finally {
                document.destroy()
            }
        } finally {
            val _ = file.delete()
        }
    }
}
