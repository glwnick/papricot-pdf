// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import eu.gn33.papricot.core.testing.engine.RedactDocument
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * Marks a few words and an area on a page of every corpus file and takes out what lies there (docs/adr/0080-redaction.md): no
 * letter may be left under a mark, and what lies beside looks as it did. tools/corpus/check-redacted.py searches the files it
 * leaves, with `redact.pdf`, for what was to go, by the marks it writes next to them.
 */
@RunWith(AndroidJUnit4::class)
class CorpusRedactionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = CorpusForms.results("redacted")
    private var lettersTaken = 0

    @Test
    fun corpusFilesHoldNothingUnderAMark() = runBlocking<Unit> {
        val problems = mutableListOf<String>()
        val chosen = InstrumentationRegistry.getArguments().getString("files")?.toRegex()
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        var redacted = 0
        try {
            for ((path, file) in CorpusForms.files().filterKeys { it !in STOPPING && chosen?.containsMatchIn(it) != false }) {
                try {
                    val time = measureTime {
                        withDocument(engine, file) { session ->
                            problems += problemsOf(engine, path, session)
                            redacted++
                        }
                    }
                    if (time > SLOW) Log.i(TAG, "$path took $time")
                } catch (refused: DocumentDamagedException) {
                    // Nothing was written, so nobody takes it for redacted; the file for it was made before.
                    Log.w(TAG, "$path: refused ${refused.cause}")
                    val _ = File(written, path).delete()
                } catch (died: EngineDiedException) {
                    Log.e(TAG, path, died)
                    problems += "$path: the engine died"
                }
            }
            redactFixture(engine)
        } finally {
            engine.close()
        }
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "Redacted $redacted files, $lettersTaken letters")
        problems.forEach { Log.e(TAG, it) }
        assertThat(problems).isEmpty()
        if (chosen == null) {
            assertThat(redacted).isAtLeast(MIN_FILES)
            assertThat(lettersTaken).isAtLeast(MIN_LETTERS)
        }
    }

    private suspend fun redactFixture(engine: RemoteDocumentEngine) {
        val file = File(instrumentation.targetContext.cacheDir, "to-redact.pdf")
        file.outputStream().use { output -> instrumentation.context.assets.open(RedactDocument.ASSET).use { it.copyTo(output) } }
        withDocument(engine, file) { session ->
            val _ = session.edit(DocumentEdit.ApplyRedactions(titles = true))
            CorpusForms.save(session, File(written, "fixture/redact.pdf"))
        }
        check(file.delete())
    }

    private suspend fun withDocument(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> Unit) {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            // Those with a password are left out: they are read the same way once open.
            (engine.open(source) as? OpenResult.Opened)?.session?.use { if (it.info.version != null) block(it) }
        }
    }

    private suspend fun problemsOf(engine: RemoteDocumentEngine, path: String, session: DocumentSession): List<String> {
        val page = pageToMark(session)
        val size = session.pageSize(page)
        val before = session.textLayout(page)
        val words = wordsToMark(before)
        val area = Rect(size.width * AREA.left, size.height * AREA.top, size.width * AREA.right, size.height * AREA.bottom)
        val marks = words.map { it.quad } + Quad.of(area)
        val pictureBefore = grayOf(session, page, size)
        val annotationsBefore = annotationsOn(session, page)
        for (mark in marks) {
            val _ = session.edit(
                DocumentEdit.AddAnnotation(page, AnnotationContent(AnnotationKind.Redact, mark.bounds, quads = listOf(mark)))
            )
        }
        val _ = session.edit(DocumentEdit.ApplyRedactions(titles = true))
        val problems = mutableListOf<String>()
        val left = session.textLayout(page)
        lettersTaken += lettersOf(before) - lettersOf(left)
        problems += lettersUnder(left, marks).map { "$path: \"$it\" is left under a mark" }
        // An annotation or a field with something under a mark goes whole.
        val places = marks.map { it.bounds } + (annotationsBefore - annotationsOn(session, page).keys).values
        val changed = changedBeside(pictureBefore, grayOf(session, page, size), places, size)
        if (changed > MAX_CHANGED) problems += "$path: looks different beside the marks ($changed pixels)"

        val file = File(written, path)
        CorpusForms.save(session, file)
        File(written, "$path.json").writeText(described(page, size, marks, words.map { it.text }).toString())
        val access = RandomAccessFile(file, "r")
        FileDescriptorSource(file.name, access.fd, access).use { source ->
            val opened = engine.open(source) as? OpenResult.Opened ?: return problems + "$path: does not open"
            opened.session.use { saved ->
                if (saved.info.repaired) problems += "$path: damaged"
                if (saved.pendingRedactions(withTitles = false) != PendingRedactions.None) problems += "$path: still has marks"
                problems += lettersUnder(saved.textLayout(page), marks).map { "$path: \"$it\" is left in the file" }
            }
        }
        return problems
    }

    /** The first page with text, of the first few; else the first. */
    private suspend fun pageToMark(session: DocumentSession): PageIndex = (0 until minOf(session.pageCount, MAX_PAGES)).map(::PageIndex)
        .firstOrNull { session.text(it).isNotBlank() } ?: PageIndex(0)

    /** Where each annotation and field on [page] is, by its number. */
    private suspend fun annotationsOn(session: DocumentSession, page: PageIndex): Map<Int, Rect> =
        session.annotations(page).associate { it.id.value to it.content.bounds } +
            session.formWidgets(page).associate { it.id.value to it.bounds }

    private class Word(val text: String, val quad: Quad)

    /** Three words from different parts of the page. */
    private fun wordsToMark(layout: TextLayout): List<Word> {
        val words = WORD.findAll(layout.text).toList()
        return listOf(FIRST, MIDDLE, LAST).map { (it * words.size).toInt() }.filter { it in words.indices }.distinct().map { index ->
            val range = words[index].range
            val first = layout.quad(range.first)
            val last = layout.quad(range.last)
            Word(words[index].value, Quad(first.upperLeft, last.upperRight, first.lowerLeft, last.lowerRight))
        }
    }

    private fun lettersOf(layout: TextLayout) = layout.text.count { !it.isWhitespace() }

    /** The letters whose middle is well within a mark; not a comma and the like, which are drawn at the edge of their place. */
    private fun lettersUnder(layout: TextLayout, marks: List<Quad>): List<Char> = (0 until layout.length).filter { index ->
        val middle = with(layout.quad(index)) { Point((upperLeft.x + lowerRight.x) / 2, (upperLeft.y + lowerRight.y) / 2) }
        layout.text[index].isLetterOrDigit() && marks.any { depthIn(it, middle) > EDGE }
    }.map { layout.text[it] }

    /** How far [point] is inside [quad] from its nearest side; negative outside. */
    private fun depthIn(quad: Quad, point: Point): Float {
        val corners = with(quad) { listOf(upperLeft, upperRight, lowerRight, lowerLeft) }
        val sides = corners.indices.map { index ->
            val from = corners[index]
            val to = corners[(index + 1) % corners.size]
            val length = hypot(to.x - from.x, to.y - from.y)
            if (length == 0f) return -1f
            ((to.x - from.x) * (point.y - from.y) - (to.y - from.y) * (point.x - from.x)) / length
        }
        return if (sides.first() >= 0) sides.min() else -sides.max()
    }

    /** One byte a pixel, at [ZOOM] or smaller. */
    private class Gray(val width: Int, val levels: ByteArray)

    private fun level(byte: Byte) = byte.toInt() and LEVELS

    private suspend fun grayOf(session: DocumentSession, page: PageIndex, size: PageSize): Gray {
        val zoom = minOf(ZOOM, MAX_SIDE / maxOf(size.width, size.height))
        return session.render(RenderRequest.wholePage(page, size, zoom)).use { pixels ->
            val bytes = ByteArray(pixels.pixels.remaining()).also { pixels.pixels.get(it) }
            val levels = ByteArray(pixels.width * pixels.height) { index ->
                val at = index / pixels.width * pixels.rowBytes + index % pixels.width * BYTES_PER_PIXEL
                ((level(bytes[at]) + level(bytes[at + 1]) + level(bytes[at + 2])) / 3).toByte()
            }
            Gray(pixels.width, levels)
        }
    }

    /** How many pixels further than [BESIDE] points from all of [places] look different. */
    private fun changedBeside(before: Gray, after: Gray, places: List<Rect>, size: PageSize): Int {
        if (before.levels.contentEquals(after.levels)) return 0
        val reach = places.map { with(it) { Rect(left - BESIDE, top - BESIDE, right + BESIDE, bottom + BESIDE) } }
        val scale = size.width / before.width
        return before.levels.indices.count { index ->
            if (abs(level(before.levels[index]) - level(after.levels[index])) <= TOLERANCE) return@count false
            val place = Point((index % before.width + 0.5f) * scale, (index / before.width + 0.5f) * scale)
            reach.none { place in it }
        }
    }

    /** What the host needs to know: the marks in shares of the page, from its top left as shown, and the words under them. */
    private fun described(page: PageIndex, size: PageSize, marks: List<Quad>, words: List<String>) = JSONObject()
        .put("page", page.value)
        .put("words", JSONArray(words))
        .put(
            "marks",
            JSONArray(
                marks.map { mark ->
                    JSONArray(
                        with(mark) { listOf(upperLeft, upperRight, lowerRight, lowerLeft) }
                            .flatMap { listOf((it.x / size.width).toDouble(), (it.y / size.height).toDouble()) }
                    )
                }
            )
        )

    private companion object {
        const val TAG = "CorpusRedactionTest"

        /** Where tools/corpus/check-redacted.py finds the files. */
        const val FOR_HOST = "/data/local/tmp/papricot-redacted"
        val SLOW = 3.seconds
        const val MAX_PAGES = 3
        const val MIN_FILES = 3700
        const val MIN_LETTERS = 23_000

        /** The area marked, in shares of the page. */
        val AREA = Rect(0.55f, 0.45f, 0.85f, 0.6f)
        val WORD = Regex("\\S{3,}")
        const val FIRST = 0.2f
        const val MIDDLE = 0.5f
        const val LAST = 0.8f
        const val EDGE = 1f

        /** A letter cut by a mark goes whole, and it may reach this far. */
        const val BESIDE = 12f
        const val ZOOM = 1f
        const val MAX_SIDE = 1200f
        const val BYTES_PER_PIXEL = 4
        const val LEVELS = 0xFF
        const val TOLERANCE = 64
        const val MAX_CHANGED = 60

        /** Reading their text stops the engine of debug builds with an assertion of MuPDF's (corpus-known-differences.tsv). */
        val STOPPING = setOf("fail", "pass").map { "verapdf/PDF_UA-1/7.2 Text/7.2-t30-$it-a.pdf" }.toSet()
    }
}
