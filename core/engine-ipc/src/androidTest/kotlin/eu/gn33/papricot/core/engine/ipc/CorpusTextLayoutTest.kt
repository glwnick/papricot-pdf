// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The text of corpus files (tools/corpus) that are written from right to left, in Chinese, and in vertical lines. Where words
 * are was measured with Poppler, an independent PDF implementation (pdftotext -bbox), and on its renderings.
 */
@RunWith(AndroidJUnit4::class)
class CorpusTextLayoutTest {
    private val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun unbind() = engine.close()

    private suspend fun layoutOf(path: String): TextLayout {
        val file = File("/data/local/tmp/papricot-corpus", path)
        if (!file.canRead()) fail("No $file; run tools/corpus/push.sh first")
        return engine.openOrFail(ByteArraySource(file.name, file.readBytes())).use { it.textLayout(PageIndex(0)) }
    }

    private fun TextLayout.areaOf(word: String): Rect {
        val start = text.indexOf(word)
        assertWithMessage("\"$word\" in \"$text\"").that(start).isAtLeast(0)
        val boxes = (start until start + word.length).map { quad(it).bounds }
        return Rect(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
    }

    /** The second word of the file is in mirror writing, so it is read from left to right. */
    @Test
    fun hebrewStartsAtTheRight() = runTest {
        val layout = layoutOf("pdfium/hebrew_mirrored.pdf")
        assertThat(layout.text.lines().map { it.trim() }).containsExactly("בנימין", "בן").inOrder()
        val starts = (0 until "בנימין".length).map { layout.quad(it).upperLeft.x }
        assertThat(starts).isInStrictOrder(reverseOrder<Float>())
        assertThat(starts.first()).isWithin(TOLERANCE).of(178f)
        assertThat(layout.quad("בנימין".lastIndex).upperRight.x).isWithin(TOLERANCE).of(150f)
        val mirrored = layout.text.lastIndexOf("בן")
        assertThat(layout.quad(mirrored).upperLeft.x).isLessThan(layout.quad(mirrored + 1).upperLeft.x)
    }

    @Test
    fun chineseAndLatinShareALine() = runTest {
        val layout = layoutOf("pdfium/pixel/xfa_specific/standard_symbols.pdf")
        val area = layout.areaOf("请参考：XML Forms Architecture (XFA) Specification")
        assertThat(area.left).isWithin(TOLERANCE).of(55.4f)
        // Each Chinese letter is as wide as the text is high.
        assertThat(layout.areaOf("参").width).isWithin(TOLERANCE).of(10f)
        assertThat(layout.areaOf("请参考").width).isWithin(TOLERANCE).of(30f)
    }

    @Test
    fun japaneseInVerticalLinesReadsFromTheTop() = runTest {
        val layout = layoutOf("verapdf/TWG test files/TWG test suite A008-pdfa1-pass-a.pdf")
        assertThat(layout.text.lines()).containsExactly("封筒には「", "」と書いてあった。", "パーソナルコンピュータを用いたＤＴＰが普及した。").inOrder()
        val first = layout.areaOf("封")
        assertThat(first.top).isWithin(TOLERANCE).of(431f)
        assertThat(first.bottom).isWithin(TOLERANCE).of(441f)
        assertThat(first.left).isWithin(TOLERANCE).of(132f)
        assertThat(first.right).isWithin(TOLERANCE).of(142f)
        val line = layout.areaOf("封筒には「")
        assertThat(line.bottom - line.top).isWithin(TOLERANCE).of(50f)
        // Left is the top, where reading starts, and lower the right, where lines beside vertical text go.
        assertThat(layout.quad(0).upperLeft.y).isLessThan(layout.quad(0).upperRight.y)
        assertThat(layout.quad(0).lowerLeft.x).isGreaterThan(layout.quad(0).upperLeft.x + 9f)
    }

    @Test
    fun aMatchInAVerticalLineIsMarkedWhereItsTextIs() = runTest {
        val path = "verapdf/TWG test files/TWG test suite A008-pdfa1-pass-a.pdf"
        val file = File("/data/local/tmp/papricot-corpus", path)
        val layout = layoutOf(path)
        engine.openOrFail(ByteArraySource(file.name, file.readBytes())).use { session ->
            for (word in listOf("封筒", "コンピュータ", "た")) {
                val hit = session.search(PageIndex(0), SearchQuery(word)).first()
                val area = layout.areaOf(word)
                assertThat(hit.bounds.top).isWithin(TOLERANCE).of(area.top)
                assertThat(hit.bounds.bottom).isWithin(TOLERANCE).of(area.bottom)
                assertThat(hit.bounds.left).isWithin(TOLERANCE).of(area.left)
                assertThat(hit.quads).hasSize(1)
            }
            val excerpt = session.search(PageIndex(0), SearchQuery("コンピュータ")).single().excerpt
            assertThat(excerpt.text).isEqualTo("パーソナルコンピュータを用いたＤＴＰが普及した。")
        }
    }

    private companion object {
        /** In points. */
        const val TOLERANCE = 1.5f
    }
}
