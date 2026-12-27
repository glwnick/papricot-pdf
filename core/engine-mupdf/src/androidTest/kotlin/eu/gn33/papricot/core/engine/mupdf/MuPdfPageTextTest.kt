// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.fonts.BundledFonts
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.PageTextContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/** The contract for text on pages against MuPDF running in the test process, and how that text looks. */
@RunWith(AndroidJUnit4::class)
class MuPdfPageTextTest : PageTextContract() {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val engine = MuPdfDocumentEngine(bundledFonts = { font, bold, italic -> BundledFonts(context.assets).read(font, bold, italic) })

    override fun createEngine(): DocumentEngine = engine

    override fun smokeSource(): DocumentSource = context.assetSource(SmokeDocument.ASSET)

    override fun scratchDirectory(): File = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    /** In every font and script, upright and on a page turned either way, saving does not move the text. */
    @Test
    fun savedTextLooksAsItDidBefore() = runTest {
        for (turns in 0..3) {
            for (text in TEXTS) {
                for (style in STYLES) {
                    opened { session ->
                        if (turns > 0) session.edit(DocumentEdit.RotatePages(listOf(PAGE), turns))
                        session.edit(DocumentEdit.AddAnnotation(PAGE, content(text, style)))
                        val before = pixels(session)
                        save(session)
                        val after = pixels(session)
                        val apart = before.indices.maxOf { abs((before[it].toInt() and BYTE) - (after[it].toInt() and BYTE)) }
                        assertWithMessage("$text in $style on a page turned $turns times").that(apart).isAtMost(ROUNDING)
                    }
                }
            }
        }
    }

    /** Each font of the app has letters of its own, bold and slanted ones too, and a font added is used once it is known. */
    @Test
    fun everyFontWritesInItsOwnLetters() = runTest {
        val looks = mutableListOf<ByteArray>()
        for (style in STYLES + PageTextStyle(PageFont.Added(ADDED))) {
            opened { session ->
                BundledFonts(context.assets).read(BundledFont.Mono, bold = true).let { session.addFont(ADDED, ByteArraySource("font", it)) }
                session.edit(DocumentEdit.AddAnnotation(PAGE, content("Letters 123", style)))
                val look = pixels(session)
                assertWithMessage("$style looks like another").that(looks.none { it.contentEquals(look) }).isTrue()
                looks += look
            }
        }
    }

    private fun content(text: String, style: PageTextStyle) =
        AnnotationContent(AnnotationKind.PageText, Rect(100f, 300f, 400f, 320f), color = 0, text = text, fontSize = 18f, textStyle = style)

    private suspend fun opened(block: suspend (DocumentSession) -> Unit) = smokeSource().use { source ->
        engine.openOrFail(source).use { block(it) }
    }

    private suspend fun save(session: DocumentSession) {
        val file = File.createTempFile("page-text", ".pdf", scratchDirectory())
        try {
            val access = RandomAccessFile(file, "rw")
            val _ = session.save(FileDescriptorFile(file.name, access.fd, access))
        } finally {
            file.delete()
        }
    }

    private suspend fun pixels(session: DocumentSession): ByteArray =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1.5f)).use { it.bytes() }

    private companion object {
        val PAGE = PageIndex(0)
        const val ADDED = "0a1b2c"
        const val BYTE = 0xFF

        /** MuPDF places the letters through one matrix more: less than what a tenth of a pixel changes along an edge. */
        const val ROUNDING = 16
        val TEXTS = listOf("Office affairs, fluently jumping over two lines of text", "שלום עולם", "日本語のテキスト")
        val STYLES = listOf(
            PageTextStyle(),
            PageTextStyle(bold = true),
            PageTextStyle(italic = true),
            PageTextStyle(bold = true, italic = true),
            PageTextStyle(PageFont.Bundled(BundledFont.Serif)),
            PageTextStyle(PageFont.Bundled(BundledFont.Mono)),
        )
    }
}
