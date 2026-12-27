// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.bytes
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * Writes every corpus file that has annotations or a form for a printer (docs/adr/0028-print.md): nothing may be over the pages
 * any more, and they must look as before. The argument `files`, a regular expression, picks some.
 */
@RunWith(AndroidJUnit4::class)
class CorpusPrintingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val chosen = InstrumentationRegistry.getArguments().getString("files")?.toRegex()

    @Test
    fun everyFileIsPrintedAsItIsShown() = runBlocking<Unit> {
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        val problems = mutableListOf<String>()
        var printed = 0
        try {
            for ((path, file) in CorpusForms.files().filterKeys { chosen?.containsMatchIn(it) ?: true }) {
                try {
                    problemsOf(engine, file)?.let { found ->
                        printed++
                        problems += found.map { "$path: $it" }
                    }
                } catch (stopped: EngineException) {
                    problems += "$path: $stopped"
                }
            }
        } finally {
            engine.close()
        }
        Log.i(TAG, "Printed $printed files")
        problems.forEach { Log.e(TAG, it) }
        assertThat(problems.filterNot { it.substringBefore(": ") in EXPLAINED }).isEmpty()
        if (chosen == null) assertThat(printed).isAtLeast(MIN_FILES)
    }

    /** What is wrong with [file] written for a printer; null for one that has nothing over its pages, or does not open. */
    private suspend fun problemsOf(engine: RemoteDocumentEngine, file: File): List<String>? {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            val opened = engine.open(source) as? OpenResult.Opened ?: return null
            opened.session.use { session ->
                val pages = (0 until session.pageCount).map(::PageIndex).filter { isOver(session, it) }.take(MAX_PAGES)
                if (pages.isEmpty()) null else compared(engine, session, pages)
            }
        }
    }

    private suspend fun isOver(session: DocumentSession, page: PageIndex): Boolean = try {
        session.annotations(page).isNotEmpty() || session.formWidgets(page).isNotEmpty()
    } catch (expected: DocumentDamagedException) {
        false
    }

    private suspend fun compared(engine: RemoteDocumentEngine, session: DocumentSession, pages: List<PageIndex>): List<String> {
        val (work, target) = List(2) { File.createTempFile("print", ".pdf", instrumentation.targetContext.cacheDir) }
        try {
            writable(work).use { made -> writable(target).use { session.writeForPrint(made, it, annotations = true) } }
            val access = RandomAccessFile(target, "r")
            return FileDescriptorSource(target.name, access.fd, access).use { source ->
                val opened = engine.open(source) as? OpenResult.Opened ?: return listOf("does not open")
                opened.session.use { copy -> differences(copy, session, pages) }
            }
        } catch (refused: DocumentDamagedException) {
            // Its pages are rendered then, which fails for a damaged page only.
            Log.w(TAG, "refused", refused)
            return listOfNotNull("refused: ${refused.message}".takeUnless { session.info.repaired })
        } finally {
            work.delete()
            target.delete()
        }
    }

    private suspend fun differences(copy: DocumentSession, session: DocumentSession, pages: List<PageIndex>): List<String> {
        return listOfNotNull(
            "${copy.pageCount} pages of ${session.pageCount}".takeIf { copy.pageCount != session.pageCount },
            "fields are left".takeIf { pages.any { copy.formWidgets(it).isNotEmpty() } },
        ) + pages.filterNot { hasScreenOnlyFields(session, it) }.mapNotNull { page ->
            val share = differingShare(imageOf(copy, page) ?: return@mapNotNull null, imageOf(session, page) ?: return@mapNotNull null)
            "page ${page.number} differs in $share of 1000".takeIf { share > MOST_DIFFERING }
        }
    }

    /** Buttons that are not for paper and empty places to sign are only drawn on screen. */
    private suspend fun hasScreenOnlyFields(session: DocumentSession, page: PageIndex): Boolean =
        session.formWidgets(page).any { it.kind == FieldKind.PushButton || it.kind == FieldKind.Signature }

    private suspend fun imageOf(session: DocumentSession, page: PageIndex): ByteArray? = try {
        session.render(RenderRequest.wholePage(page, session.pageSize(page), zoom = 1f)).use { it.bytes() }
    } catch (expected: DocumentDamagedException) {
        null
    } catch (expected: IllegalArgumentException) {
        // Larger than a page is rendered whole.
        null
    }

    /** How many of a thousand channels of [first] and [second] differ. */
    private fun differingShare(first: ByteArray, second: ByteArray): Int {
        if (first.size != second.size) return PER_MILLE
        val differing = first.indices.count { abs((first[it].toInt() and BYTE) - (second[it].toInt() and BYTE)) > CHANNEL_TOLERANCE }
        return (differing.toLong() * PER_MILLE / first.size).toInt()
    }

    private fun writable(file: File) = RandomAccessFile(file, "rw").let { FileDescriptorFile(file.name, it.fd, it) }

    private companion object {
        const val TAG = "CorpusPrintingTest"
        const val MAX_PAGES = 3
        const val MIN_FILES = 400
        const val BYTE = 0xFF
        const val CHANNEL_TOLERANCE = 32
        const val PER_MILLE = 1000
        const val MOST_DIFFERING = 2

        /** The value of their one field is a dictionary, made to stop readers: no copy can be made, and the pages are rendered. */
        val EXPLAINED = setOf("pdfium/bug_900552.pdf", "pdfium/bug_901654.pdf", "pdfium/bug_901654_2.pdf")
    }
}
