// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Text marked through the corners of its characters (docs/adr/0039-text-markup.md), in corpus files (tools/corpus) written
 * from right to left and in vertical lines: the marks keep their quads, and are drawn over those characters, a highlight
 * across them and the lines along the side their letters stand on. Text boxes are written on a corpus page in each
 * script (docs/adr/0042-text-boxes.md), and drawn with their text in them. Each file is saved, as the app saves, for
 * tools/corpus/check-marked.py to check that Poppler and Ghostscript draw the mark or the box as MuPDF does.
 */
@RunWith(AndroidJUnit4::class)
class CorpusTextMarkupTest {
    private val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun unbind() {
        engine.close()
        handMarkedFilesToTheHost()
    }

    @Test
    fun hebrewIsMarkedFromTheRight() = runTest {
        for (kind in KINDS) checkMark(HEBREW, "בנימין", kind) { quad -> assertThat(quad.upperLeft.x).isGreaterThan(quad.upperRight.x) }
    }

    @Test
    fun japaneseInVerticalLinesIsMarkedFromTheTop() = runTest {
        for (kind in KINDS) checkMark(JAPANESE, "封筒には", kind) { quad -> assertThat(quad.upperLeft.y).isLessThan(quad.upperRight.y) }
    }

    @Test
    fun textBoxesInEveryScriptAreDrawnWithTheirText() = runTest {
        for ((script, text) in TEXT_BOXES) {
            val file = File("/data/local/tmp/papricot-corpus", BLANK)
            if (!file.canRead()) fail("No $file; run tools/corpus/push.sh first")
            engine.openOrFail(ByteArraySource(file.name, file.readBytes())).use { session ->
                val before = pixelsOf(session)
                val content = AnnotationContent(
                    kind = AnnotationKind.FreeText,
                    bounds = BOX,
                    color = RED,
                    interiorColor = YELLOW,
                    borderWidth = 1f,
                    text = text,
                    fontSize = 14f,
                    // The callout in Latin letters points to the page's corner.
                    callout = Point(20f, 20f).takeIf { script == "latin" },
                )
                val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
                val box = session.annotations(PAGE).single { it.id == id }.content.bounds
                assertWithMessage("$script text").that(session.annotations(PAGE).single { it.id == id }.content.text).isEqualTo(text)
                checkText(script, box, before, pixelsOf(session))
                save(session, "${file.nameWithoutExtension}-textbox_$script.pdf")
            }
        }
    }

    /**
     * Inside [box], as drawn [after] the text box was added, it is filled and has its text: pixels in neither the fill's
     * color nor the paper's.
     */
    private fun checkText(script: String, box: Rect, before: Pixels, after: Pixels) {
        var filled = 0
        var text = 0
        for (y in (box.top * ZOOM).toInt() + BORDER_PIXELS until (box.bottom * ZOOM).toInt() - BORDER_PIXELS) {
            for (x in (box.left * ZOOM).toInt() + BORDER_PIXELS until (box.right * ZOOM).toInt() - BORDER_PIXELS) {
                if (after[x, y] == OPAQUE_YELLOW) filled++ else if (after[x, y] != before[x, y]) text++
            }
        }
        assertWithMessage("$script fill").that(filled).isGreaterThan(0)
        assertWithMessage("$script text pixels").that(text).isGreaterThan(MIN_TEXT_PIXELS)
    }

    /** Marks [word], the first on page 1 of [path], as [kind] over the area its characters give, read as [direction] says. */
    private suspend fun checkMark(path: String, word: String, kind: AnnotationKind, direction: (Quad) -> Unit) {
        val file = File("/data/local/tmp/papricot-corpus", path)
        if (!file.canRead()) fail("No $file; run tools/corpus/push.sh first")
        engine.openOrFail(ByteArraySource(file.name, file.readBytes())).use { session ->
            val layout = session.textLayout(PAGE)
            val start = layout.text.indexOf(word)
            assertWithMessage("\"$word\" in \"${layout.text}\"").that(start).isAtLeast(0)
            val first = layout.quad(start)
            val last = layout.quad(start + word.length - 1)
            // As a selection gives it: from the start of its first character to the end of its last, along their line.
            val quad = Quad(
                upperLeft = first.upperLeft,
                upperRight = last.upperRight,
                lowerLeft = first.lowerLeft,
                lowerRight = last.lowerRight
            )
            direction(quad)
            val before = pixelsOf(session)
            val content = AnnotationContent(kind = kind, bounds = quad.bounds, color = RED, quads = listOf(quad))
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
            val read = session.annotations(PAGE).single { it.id == id }.content.quads.single()
            for ((corner, wanted) in read.corners().zip(quad.corners())) {
                assertWithMessage("$kind corner $corner").that(hypot(corner.x - wanted.x, corner.y - wanted.y)).isAtMost(POINT_TOLERANCE)
            }
            checkDrawn(kind, quad, before, pixelsOf(session))
            save(session, "${file.nameWithoutExtension}-${kind.name.lowercase()}.pdf")
        }
    }

    /** Saves [session] into [name], in the test's own storage, which the test may write. */
    private suspend fun save(session: DocumentSession, name: String) {
        val target = File(marked.apply { mkdirs() }, name)
        val descriptor = ParcelFileDescriptor.open(
            target,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
        )
        // The session owns the file it saved into, and closes it.
        val _ = session.save(FileDescriptorFile(name, descriptor.fileDescriptor, descriptor))
    }

    /**
     * Where [before] and [after] differ is on the mark: within its quad, beyond its ends no further than a highlight's
     * rounded ends reach; a line on the lower half, where the letters stand. A highlight covers the paper between them.
     */
    private fun checkDrawn(kind: AnnotationKind, quad: Quad, before: Pixels, after: Pixels) {
        val place = QuadPlace(quad)
        var changed = 0
        var paper = 0
        var paperChanged = 0
        for (index in 0 until before.width * before.height) {
            val x = index % before.width
            val y = index / before.width
            val (along, up) = place.of(Point((x + 0.5f) / ZOOM, (y + 0.5f) / ZOOM))
            val differs = before[x, y] != after[x, y]
            if (differs) {
                changed++
                val where = "$kind at ($x, $y): $along along, $up up"
                assertWithMessage(where).that(along in -END_REACH..1f + END_REACH).isTrue()
                assertWithMessage(where).that(up in -EDGE..if (kind == AnnotationKind.Highlight) 1f + EDGE else 0.5f).isTrue()
            }
            val inside = along in INNER..1f - INNER && up in INNER..1f - INNER
            if (kind == AnnotationKind.Highlight && inside && before[x, y] == WHITE) {
                paper++
                if (differs) paperChanged++
            }
        }
        assertWithMessage("$kind changed pixels").that(changed).isGreaterThan(0)
        if (kind == AnnotationKind.Highlight) assertWithMessage("highlighted paper").that(paperChanged).isEqualTo(paper)
    }

    private suspend fun pixelsOf(session: DocumentSession): Pixels =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), ZOOM)).use { rendered ->
            Pixels(
                rendered.width,
                rendered.height,
                IntArray(rendered.width * rendered.height) { rendered.argbAt(it % rendered.width, it / rendered.width) }
            )
        }

    private class Pixels(val width: Int, val height: Int, private val argb: IntArray) {
        operator fun get(x: Int, y: Int): Int = argb[y * width + x]
    }

    /** Where a point is in [quad]: how far along it, from its start to its end, and how far up, from its lower edge; 0 to 1 inside. */
    private class QuadPlace(quad: Quad) {
        private val origin = quad.lowerLeft
        private val alongX = quad.lowerRight.x - origin.x
        private val alongY = quad.lowerRight.y - origin.y
        private val upX = quad.upperLeft.x - origin.x
        private val upY = quad.upperLeft.y - origin.y
        private val determinant = alongX * upY - alongY * upX

        init {
            assertThat(abs(determinant)).isGreaterThan(0f)
        }

        fun of(point: Point): Pair<Float, Float> {
            val dx = point.x - origin.x
            val dy = point.y - origin.y
            return (dx * upY - dy * upX) / determinant to (alongX * dy - alongY * dx) / determinant
        }
    }

    private fun Quad.corners() = listOf(upperLeft, upperRight, lowerLeft, lowerRight)

    companion object {
        private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

        /** Where tools/corpus/check-marked.py finds the saved files. */
        private const val MARKED_FOR_HOST = "/data/local/tmp/papricot-corpus-marked"

        /** Where the marked files are saved, until [handMarkedFilesToTheHost]; kept from test to test. */
        private val marked get() = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "corpus-marked")

        @JvmStatic
        @BeforeClass
        fun startWithoutMarkedFiles() {
            marked.deleteRecursively()
            shell("rm -rf $MARKED_FOR_HOST")
        }

        /**
         * Copies the files saved so far where `adb` reads them once the test app is gone: Gradle uninstalls it after the
         * run. A command runs without a shell, so its paths have no spaces, as file names may.
         */
        private fun handMarkedFilesToTheHost() {
            shell("rm -rf $MARKED_FOR_HOST")
            shell("cp -r ${marked.absolutePath} $MARKED_FOR_HOST")
        }

        private fun shell(command: String) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
                // Reading the output to its end waits for the command to finish.
                val _ = it.readBytes()
            }
        }

        private const val HEBREW = "pdfium/hebrew_mirrored.pdf"
        private const val BLANK = "pdfium/about_blank.pdf"
        private const val JAPANESE = "verapdf/TWG test files/TWG test suite A008-pdfa1-pass-a.pdf"
        private val PAGE = PageIndex(0)
        private val KINDS = listOf(AnnotationKind.Highlight, AnnotationKind.Underline, AnnotationKind.StrikeOut, AnnotationKind.Squiggly)
        private const val RED = 0xFF0000
        private const val YELLOW = 0xFFEB3B
        private const val OPAQUE_YELLOW = -0x14c5
        private const val BORDER_PIXELS = 4

        /** Far fewer than a few letters at this zoom draw, and far more than a fill's edge. */
        private const val MIN_TEXT_PIXELS = 200

        /** Where the text boxes are written on the blank page, wide enough for every text in one line. */
        private val BOX = Rect(72f, 500f, 400f, 520f)

        /** A text in each script, by the name the saved file has. */
        private val TEXT_BOXES = listOf(
            "hebrew" to "\u05D1\u05D3\u05D9\u05E7\u05D4 \u05E9\u05E0\u05D9\u05D9\u05D4",
            "arabic" to "\u0645\u0631\u0627\u062C\u0639\u0629 \u062B\u0627\u0646\u064A\u0629",
            "japanese" to "\u3082\u3046\u4E00\u5EA6\u78BA\u8A8D",
            "chinese" to "\u518D\u6B21\u68C0\u67E5",
            "korean" to "\uB2E4\uC2DC \uD655\uC778",
            "latin" to "Revoir \u00E7a, \u00FCber & <tags>",
        )
        private const val WHITE = -0x1
        private const val ZOOM = 3f
        private const val POINT_TOLERANCE = 0.01f

        /** A highlight's rounded ends reach a quarter of its height beyond them (pdf-appearance.c); a short word is 2 heights long. */
        private const val END_REACH = 0.2f

        /** Anti-aliasing reaches a pixel beyond a shape's edge: a fraction of a line's height at this zoom. */
        private const val EDGE = 0.1f

        /** Away from the quad's edges, where anti-aliasing leaves paper as it was. */
        private const val INNER = 0.15f
    }
}
