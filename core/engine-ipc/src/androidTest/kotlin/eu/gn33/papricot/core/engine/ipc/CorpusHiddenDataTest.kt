// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.HiddenDocument
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * Takes hidden data out of every corpus file that has some (docs/adr/0075-removing-hidden-data.md): its first pages look as they did,
 * and it finds nothing more in what it saved. Then each kind out of `hidden.pdf`. tools/corpus/check-sanitized.py
 * searches the files it leaves for what was to go.
 */
@RunWith(AndroidJUnit4::class)
class CorpusHiddenDataTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = CorpusForms.results("hidden")

    @Test
    fun corpusFilesHoldNothingHiddenOnceItIsRemoved() = runBlocking<Unit> {
        val problems = mutableListOf<String>()
        val cleaned = HashMap<HiddenData, Int>()
        val chosen = InstrumentationRegistry.getArguments().getString("files")?.toRegex()
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        var described = 0
        try {
            for ((path, file) in CorpusForms.files().filterKeys { it !in STOPPING && chosen?.containsMatchIn(it) != false }) {
                try {
                    withDocument(engine, file) { session ->
                        val found = session.hiddenData().keys - SEEN
                        // Nearly every file says something of itself, so of those with no more only some are saved.
                        val isPlain = (found - COMMON).isEmpty()
                        if (found.isEmpty() || isPlain && described++ % ONE_OF != 0) return@withDocument
                        problems += problemsOf(engine, path, session)
                        for (kind in found) cleaned[kind] = (cleaned[kind] ?: 0) + 1
                    }
                } catch (refused: DocumentDamagedException) {
                    // Nothing was written, so nobody takes it for clean.
                    Log.w(TAG, "$path: refused", refused)
                } catch (died: EngineDiedException) {
                    Log.e(TAG, path, died)
                    problems += "$path: the engine died"
                }
            }
            problems += clean(engine)
        } finally {
            engine.close()
        }
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "Cleaned $cleaned")
        problems.forEach { Log.e(TAG, it) }
        assertThat(problems).isEmpty()
        if (chosen == null) for ((kind, least) in MIN_FILES) assertThat(cleaned[kind] ?: 0).isAtLeast(least)
    }

    /** Takes each kind out of `hidden.pdf`, and all of them. */
    private suspend fun clean(engine: RemoteDocumentEngine): List<String> {
        val file = File(instrumentation.targetContext.cacheDir, "to-clean.pdf")
        file.outputStream().use { output -> instrumentation.context.assets.open(HiddenDocument.ASSET).use { it.copyTo(output) } }
        val choices = HiddenData.entries.associate { it.name to setOf(it) } + ("All" to HiddenData.entries.toSet())
        return choices.flatMap { (name, kinds) ->
            withDocument(engine, file) { session ->
                session.edit(DocumentEdit.RemoveHiddenData(kinds))
                save(session, "$KINDS/$name.pdf")
            }
            listOfNotNull("$name: not written".takeUnless { File(written, "$KINDS/$name.pdf").length() > 0 })
        }.also { check(file.delete()) }
    }

    private suspend fun withDocument(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> Unit) {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            // Those with a password are left out: they are read the same way once open.
            (engine.open(source) as? OpenResult.Opened)?.session?.use { if (it.info.version != null) block(it) }
        }
    }

    private suspend fun problemsOf(engine: RemoteDocumentEngine, path: String, session: DocumentSession): List<String> {
        val before = looksOf(session)
        val texts = textsOf(session)
        val problems = mutableListOf<String>()
        // What a reader sees or feels stays for now, so the pages can be compared.
        session.edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet() - SEEN - HiddenData.Attachments))
        if (looksOf(session) != before) problems += "$path: looks different"
        if (textsOf(session) != texts) problems += "$path: reads differently"
        session.edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet() - SEEN))
        val file = save(session, path)
        val access = RandomAccessFile(file, "r")
        FileDescriptorSource(file.name, access.fd, access).use { source ->
            val opened = engine.open(source) as? OpenResult.Opened ?: return problems + "$path: does not open"
            opened.session.use { saved ->
                val left = saved.hiddenData() - SEEN
                if (left.isNotEmpty()) problems += "$path: still has $left"
                if (saved.info.repaired) problems += "$path: damaged"
            }
        }
        return problems
    }

    /** Writes the document of [session] as [path] and returns the file; its folder is made. */
    private suspend fun save(session: DocumentSession, path: String): File {
        val file = File(written, path)
        check(file.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $file" }
        // The session reads the document from there afterwards, and closes it.
        val access = RandomAccessFile(file, "rw")
        assertWithMessage(path).that(session.save(FileDescriptorFile(file.name, access.fd, access)).incremental).isFalse()
        return file
    }

    private suspend fun looksOf(session: DocumentSession): List<Long?> = firstPages(session) { page ->
        val size = session.pageSize(page)
        val zoom = minOf(1f, MAX_SIDE / maxOf(size.width, size.height))
        session.render(RenderRequest.wholePage(page, size, zoom)).use { pixels -> CRC32().apply { update(pixels.pixels) }.value }
    }

    private suspend fun textsOf(session: DocumentSession): List<String?> = firstPages(session, session::text)

    private suspend fun <T> firstPages(session: DocumentSession, read: suspend (PageIndex) -> T): List<T?> =
        List(minOf(session.pageCount, MAX_PAGES)) { page ->
            try {
                read(PageIndex(page))
            } catch (expected: DocumentDamagedException) {
                null
            }
        }

    private companion object {
        const val TAG = "CorpusHiddenDataTest"

        /** Where tools/corpus/check-sanitized.py finds the files. */
        const val FOR_HOST = "/data/local/tmp/papricot-hidden"

        /** The folder of `hidden.pdf` without each kind. */
        const val KINDS = "kinds"
        const val MAX_PAGES = 3
        const val MAX_SIDE = 1000f
        const val ONE_OF = 20
        val SEEN = setOf(HiddenData.Comments, HiddenData.Links)
        val COMMON = setOf(HiddenData.Details, HiddenData.EarlierVersions)
        val MIN_FILES = mapOf(
            HiddenData.Scripts to 70,
            HiddenData.Attachments to 120,
            HiddenData.Layers to 4,
            HiddenData.PrivateData to 8,
            HiddenData.Thumbnails to 8,
        )

        /** Reading their text stops the engine of debug builds with an assertion of MuPDF's (corpus-known-differences.tsv). */
        val STOPPING = setOf("fail", "pass").map { "verapdf/PDF_UA-1/7.2 Text/7.2-t30-$it-a.pdf" }.toSet()
    }
}
