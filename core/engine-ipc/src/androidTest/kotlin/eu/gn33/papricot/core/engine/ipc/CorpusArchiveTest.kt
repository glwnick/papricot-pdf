// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.signing.PadesSigner
import eu.gn33.papricot.core.signing.SigningIdentity
import eu.gn33.papricot.core.testing.engine.TestCertificates
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Makes every kind of change to files of the corpus that are made for archives (PDF/A), each in a file of its own, `CHANGE/PATH`:
 * tools/interop/check-archive.py has veraPDF tell which of them still are (docs/adr/0081-pdf-a-after-changes.md).
 */
@RunWith(AndroidJUnit4::class)
class CorpusArchiveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = CorpusForms.results("archive")
    private val signer by lazy {
        val (key, chain) = TestCertificates.load(instrumentation.context.assets.open(TestCertificates.LEGACY))
        PadesSigner(SigningIdentity(key, chain))
    }
    private val work = File(instrumentation.targetContext.cacheDir, "archive-work.pdf")

    @Test
    fun everyChangeIsMadeToFilesForArchives() = runBlocking<Unit> {
        val chosen = InstrumentationRegistry.getArguments().getString("files")?.toRegex()
        val files = spread().filterKeys { chosen?.containsMatchIn(it) != false }
        val changes = edits() + others()
        RemoteDocumentEngine(instrumentation.targetContext).use { engine ->
            for ((path, file) in files) {
                for ((name, change) in changes) withDocument(engine, file) { change(it, targetOf(name, path)) }
            }
            // Few of them have a form, so each that does is filled in.
            for ((path, file) in valid()) withDocument(engine, file) { if (it.info.fillableWidgetCount > 0) fill(it, path) }
        }
        val _ = work.delete()
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "${files.size} files, ${changes.size} changes")
        if (chosen == null) assertThat(files.size).isAtLeast(MIN_FILES)
    }

    private suspend fun fill(session: DocumentSession, path: String) {
        for (page in List(session.pageCount, ::PageIndex)) {
            val fillable = session.formWidgets(page).filter { it.isFillable }
            for ((count, widget) in fillable.withIndex()) CorpusForms.editOf(page, widget, count)?.let { session.edit(it) }
        }
        if (session.editState().canUndo) CorpusForms.save(session, targetOf("filled", path))
    }

    private fun targetOf(change: String, path: String): File {
        val target = File(written, "$change/$path")
        check(target.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $target" }
        return target
    }

    /** The files that veraPDF's authors made to follow a part of the standard, but for the few too large to be written so often. */
    private fun valid(): Map<String, File> = CorpusForms.files()
        .filter { (path, file) -> path.startsWith("verapdf/PDF_A-") && "-pass-" in path && file.length() <= MAX_BYTES }

    /** Some valid files of each part of the standard, from all over it. */
    private fun spread(): Map<String, File> = valid().entries
        .groupBy { it.key.split('/')[1] }.values
        .flatMap { of -> List(minOf(of.size, OF_EACH)) { of[it * of.size / minOf(of.size, OF_EACH)] } }
        .associate { it.key to it.value }

    /** Changes a reader makes and then saves. */
    private fun edits(): Map<String, suspend (DocumentSession, File) -> Unit> {
        val annotations = ANNOTATIONS.associateWith { InteropSamples.all.getValue(it) }
        val flattened = ANNOTATIONS.filter { !it.startsWith("pagetext") }
            .associate { "flattened-$it" to InteropSamples.all.getValue(it) + DocumentEdit.FlattenAllAnnotations }
        val page = listOf(InteropSamples.PAGE)
        val others = mapOf(
            "details" to DocumentEdit.SetDetails("Annual report", "Dana Levi", "Numbers", "one, two"),
            "outline" to DocumentEdit.AddOutlineEntries("Bookmarks", listOf(DocumentEdit.OutlineEntry("First", PageIndex(0)))),
            "hidden-details" to DocumentEdit.RemoveHiddenData(setOf(HiddenData.Details)),
            "hidden-others" to DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet() - HiddenData.Details),
            "page-turned" to DocumentEdit.RotatePages(page, 1),
            "page-copied" to DocumentEdit.DuplicatePages(page),
            "page-blank" to DocumentEdit.InsertBlankPage(0, PageSize(A4_WIDTH, A4_HEIGHT)),
        ).mapValues { listOf(it.value) }
        val area = DocumentEdit.RedactionArea(PageIndex(0))
        val redacted = listOf(DocumentEdit.MarkForRedaction(listOf(area)), DocumentEdit.ApplyRedactions())
        return (annotations + flattened + others + ("redacted" to redacted)).mapValues { (_, edits) ->
            val change: suspend (DocumentSession, File) -> Unit = { session, target ->
                edits.forEach { session.edit(it) }
                CorpusForms.save(session, target)
            }
            change
        }
    }

    /** Files made of the document, which stays as it is. */
    private fun others(): Map<String, suspend (DocumentSession, File) -> Unit> =
        CompressionLevel.entries.associate { level ->
            val change: suspend (DocumentSession, File) -> Unit = { session, target ->
                writable(work).use { copy -> session.startCompressing(copy).use { made -> writable(target).use { made.write(level, it) } } }
            }
            "compressed-${level.name.lowercase()}" to change
        } + mapOf<String, suspend (DocumentSession, File) -> Unit>(
            "extracted" to { session, target -> writable(target).use { session.extractPages(listOf(PageIndex(0)), it) } },
            "signed" to { session, target ->
                val look = SignatureAppearance(null, listOf("Digitally signed by Ana Pop", "27 Dec 2026"))
                val signature = NewSignature(SignaturePlace.NewField(PageIndex(0), SIGNED), look, "Ana Pop", reason = "", location = "")
                // One certified already allows no other signature.
                if (session.info.certification == null) writable(target).use { val _ = session.sign(signature, signer, it) }
            },
        )

    private suspend fun withDocument(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> Unit) {
        val access = RandomAccessFile(file, "r")
        FileDescriptorSource(file.name, access.fd, access).use { source ->
            (engine.open(source) as OpenResult.Opened).session.use { block(it) }
        }
    }

    private fun writable(file: File): FileDescriptorFile {
        val access = RandomAccessFile(file, "rw")
        access.setLength(0)
        return FileDescriptorFile(file.name, access.fd, access)
    }

    private companion object {
        const val TAG = "CorpusArchiveTest"

        /** Where tools/interop/check-archive.py finds the files. */
        const val FOR_HOST = "/data/local/tmp/papricot-archive"
        const val OF_EACH = 8
        const val MIN_FILES = 60
        const val MAX_BYTES = 500_000L
        val SIGNED = Rect(100f, 100f, 300f, 160f)
        const val A4_WIDTH = 595f
        const val A4_HEIGHT = 842f

        /** One or two of every kind, as each kind is written in its own way ([InteropSamples]). */
        val ANNOTATIONS = listOf(
            "ink-pen", "ink-highlighter", "mark-highlight", "mark-underline", "mark-squiggly", "mark-redact", "shape-rectangle",
            "shape-rectangle-translucent", "shape-cloud", "line-arrow", "note-comment", "textbox-latin", "textbox-arabic", "stamp-dated",
            "stamp-picture-png", "stamp-picture-jpeg", "signature-dated", "pagetext-sans", "pagetext-hebrew",
        )
    }
}
