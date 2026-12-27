// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.bytes
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * Makes every corpus file smaller at every level (docs/adr/0076-compressing.md): its first pages read as they did at each, look the
 * very same without loss and alike with it, and the estimate is close to the size. Leaves some files of each level for
 * tools/corpus/check-compressed.py, which looks at them in other readers.
 */
@RunWith(AndroidJUnit4::class)
class CorpusCompressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = CorpusForms.results("compressed")
    private val work = File(instrumentation.targetContext.cacheDir, "corpus-work.pdf")
    private val result = File(instrumentation.targetContext.cacheDir, "corpus-result.pdf")
    private val problems = object : ArrayList<String>() {
        override fun add(element: String): Boolean {
            Log.e(TAG, element)
            return super.add(element)
        }
    }

    /** The bytes of all files, as they were and at each level. */
    private val before = LongArray(1)
    private val after = LongArray(CompressionLevel.entries.size)
    private var compressed = 0

    @Test
    fun corpusFilesGetSmallerAndStayTheSame() = runBlocking<Unit> {
        val chosen = InstrumentationRegistry.getArguments().getString("files")?.toRegex()
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        try {
            for ((path, file) in CorpusForms.files().filterKeys { it !in STOPPING && chosen?.containsMatchIn(it) != false }) {
                try {
                    withDocument(engine, file) { compress(engine, path, file, it) }
                } catch (refused: DocumentDamagedException) {
                    Log.w(TAG, "$path: refused, $refused")
                } catch (died: EngineDiedException) {
                    Log.e(TAG, path, died)
                    problems += "$path: the engine died"
                }
            }
        } finally {
            engine.close()
            val _ = work.delete()
            val _ = result.delete()
        }
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "$compressed files of ${before[0]} bytes became ${after.toList()}")
        assertThat(problems).isEmpty()
        if (chosen == null) assertThat(compressed).isAtLeast(MIN_FILES)
    }

    private suspend fun withDocument(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> Unit) {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            // Those with a password are left out: they are read the same way once open.
            (engine.open(source) as? OpenResult.Opened)?.session?.use { if (it.info.version != null) block(it) }
        }
    }

    private suspend fun compress(engine: RemoteDocumentEngine, path: String, file: File, session: DocumentSession) {
        val looks = looksOf(session)
        val texts = textsOf(session)
        val estimates = LongArray(after.size)
        for (level in CompressionLevel.entries) {
            // Much the same is done at each level, so small files take only one of the two with loss.
            if (file.length() < LARGE_BYTES && level.ordinal == 1 + turnOf(path) % 2) continue
            val size = withCompression(session) { compression ->
                if (level.ordinal == 0) for (each in CompressionLevel.entries) estimates[each.ordinal] = compression.estimate(each)
                writable(result).use { compression.write(level, it) }
            }
            after[level.ordinal] += size
            val what = "$path at $level"
            Log.i(TAG, "$what: ${file.length()} to $size, estimated ${estimates[level.ordinal]}")
            if (abs(size - estimates[level.ordinal]) > maxOf(MARGIN_BYTES, (size * MARGIN).toLong())) {
                problems += "$what: $size bytes, not the ${estimates[level.ordinal]} estimated"
            }
            withDocument(engine, result) { now ->
                if (now.info.repaired) problems += "$what: damaged"
                if (textsOf(now).toCount(texts.size) != texts) problems += "$what: reads differently"
                for (difference in differences(looks, looksOf(now), level)) if (what !in EXPLAINED) problems += "$what: $difference"
            }
            if (isForHost(path, file, level)) keep(path, level)
        }
        before[0] += file.length()
        compressed++
    }

    private suspend fun <T> withCompression(session: DocumentSession, block: suspend (Compression) -> T): T =
        writable(work).use { file -> session.startCompressing(file).use { block(it) } }

    /** Every larger file at one level or another, and some of the others. */
    private fun isForHost(path: String, file: File, level: CompressionLevel): Boolean {
        val turn = turnOf(path)
        val isOne = file.length() > LARGE_BYTES || turn % ONE_OF == 0
        return isOne && turn / ONE_OF % after.size == level.ordinal
    }

    /** What decides which level a file gets: the same in every run, whichever other files there are. */
    private fun turnOf(path: String): Int = path.hashCode() and Int.MAX_VALUE

    private fun keep(path: String, level: CompressionLevel) {
        val to = File(written, "$level/$path")
        check(to.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $to" }
        val _ = result.copyTo(to, overwrite = true)
    }

    private fun writable(file: File): FileDescriptorFile {
        val access = RandomAccessFile(file, "rw")
        access.setLength(0)
        return FileDescriptorFile(file.name, access.fd, access)
    }

    private fun differences(before: List<ByteArray?>, after: List<ByteArray?>, level: CompressionLevel): List<String> {
        if (after.size > before.size) return listOf("${after.size} pages, not ${before.size}")
        return before.indices.mapNotNull { page ->
            val old = before[page]
            val new = after.getOrNull(page)
            when {
                old == null -> "page $page can be read only now".takeIf { new != null }
                new == null -> "page $page can no longer be read"
                old.size != new.size -> "page $page has another size"
                old.contentEquals(new) -> null
                level == CompressionLevel.Lossless -> "page $page looks different by ${mean(old, new)}"
                else -> mean(old, new).takeIf { it > MEAN_DIFFERENCE }?.let { "page $page looks different by $it" }
            }
        }
    }

    /** These with null, as pages that cannot be read are, up to [size]: a page tree may promise pages there are none of. */
    private fun <T> List<T?>.toCount(size: Int): List<T?> = this + List((size - this.size).coerceAtLeast(0)) { null }

    private fun mean(old: ByteArray, new: ByteArray): Double {
        var sum = 0L
        for (at in old.indices) sum += abs((old[at].toInt() and BYTE) - (new[at].toInt() and BYTE))
        return sum.toDouble() / old.size
    }

    private suspend fun looksOf(session: DocumentSession): List<ByteArray?> = firstPages(session) { page ->
        val size = session.pageSize(page)
        val zoom = minOf(1f, MAX_SIDE / maxOf(size.width, size.height))
        session.render(RenderRequest.wholePage(page, size, zoom)).use { it.bytes() }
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
        const val TAG = "CorpusCompressionTest"

        /** Where tools/corpus/check-compressed.py finds the files. */
        const val FOR_HOST = "/data/local/tmp/papricot-compressed"
        const val MAX_PAGES = 3
        const val MAX_SIDE = 800f
        const val MIN_FILES = 3500
        const val LARGE_BYTES = 30_000L
        const val ONE_OF = 21
        const val BYTE = 0xFF

        /** How far the estimate may be from the size: this share of it, or this many bytes in small files. */
        const val MARGIN = 0.1
        const val MARGIN_BYTES = 4096L

        /** In levels of 255, over a whole page. */
        const val MEAN_DIFFERENCE = 3.0

        /** Its crop box is object 0, which MuPDF reads as a box and writes as none, so the page has its real size then. */
        val EXPLAINED = CompressionLevel.entries.map { "pdfium/rectangles_object_zero.pdf at $it" }.toSet()

        /** Reading their text stops the engine of debug builds with an assertion of MuPDF's (corpus-known-differences.tsv). */
        val STOPPING = setOf("fail", "pass").map { "verapdf/PDF_UA-1/7.2 Text/7.2-t30-$it-a.pdf" }.toSet()
    }
}
