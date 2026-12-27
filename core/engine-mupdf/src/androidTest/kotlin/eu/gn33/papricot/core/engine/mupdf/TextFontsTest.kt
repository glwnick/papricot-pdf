// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Text the app writes brings only the letters it uses, and says what they stand for (docs/adr/0078-fonts-for-added-text.md):
 * MuPDF embedded the whole font, 24 MB of it for a word of Japanese, and joined or shaped letters read as nothing.
 */
@RunWith(AndroidJUnit4::class)
class TextFontsTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun aTextBoxAddsLittleToTheFileInEveryScript() = runTest {
        for (text in TEXTS) assertSmall(text, textBox(text))
    }

    @Test
    fun aStampAddsLittleToTheFileInEveryScript() = runTest {
        for (text in TEXTS) assertSmall(text, stamp(text))
    }

    @Test
    fun flattenedTextReadsAsItWasTyped() = runTest {
        for (text in TEXTS) {
            for (edit in listOf(textBox(text), stamp(text))) {
                opened { session ->
                    val before = session.textLayout(PAGE).text
                    session.edit(edit)
                    session.edit(DocumentEdit.FlattenAllAnnotations)
                    val added = session.textLayout(PAGE).text.removePrefix(before).filterNot { it.isWhitespace() || it in MARKS }
                    assertWithMessage("${edit::class.simpleName} of $text").that(added).isEqualTo(text.filterNot { it.isWhitespace() })
                    for (word in text.split(' ')) {
                        assertWithMessage("search for $word").that(session.search(PAGE, SearchQuery(word))).isNotEmpty()
                    }
                }
            }
        }
    }

    /** Cutting a font changes nothing one sees: the box looks the same once the file is read again. */
    @Test
    fun aTextBoxLooksTheSameInTheFile() = runTest {
        for (text in TEXTS) {
            opened { session ->
                session.edit(textBox(text))
                val shown = pixels(session)
                MuPdfDocumentEngine().openOrFail(ByteArraySource("saved.pdf", written(session))).use {
                    assertWithMessage(text).that(pixels(it).contentEquals(shown)).isTrue()
                }
            }
        }
    }

    private suspend fun assertSmall(text: String, edit: DocumentEdit) = opened { session ->
        val before = written(session).size
        session.edit(edit)
        val added = written(session).size - before
        assertWithMessage("bytes ${edit::class.simpleName} of $text adds").that(added).isLessThan(MAX_ADDED_BYTES)
    }

    private suspend fun opened(block: suspend (DocumentSession) -> Unit) {
        context.assetSource(SmokeDocument.ASSET).use { source -> MuPdfDocumentEngine().openOrFail(source).use { block(it) } }
    }

    private suspend fun written(session: DocumentSession): ByteArray {
        val file = File.createTempFile("text-fonts", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            val access = RandomAccessFile(file, "rw")
            val _ = session.save(FileDescriptorFile(file.name, access.fd, access))
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    private suspend fun pixels(session: DocumentSession): ByteArray =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 2f)).use { it.bytes() }

    private fun textBox(text: String) =
        DocumentEdit.AddAnnotation(PAGE, AnnotationContent(AnnotationKind.FreeText, Rect(100f, 600f, 500f, 620f), color = 0, text = text))

    private fun stamp(text: String) = DocumentEdit.AddStamp(PAGE, Rect(100f, 600f, 500f, 700f), Stamp.Words("SBText", text, "", 0))

    private companion object {
        val PAGE = PageIndex(0)

        /** The Latin one has letters fonts join, the others letters whose shape depends on their neighbours. */
        val TEXTS = listOf(
            "Office affairs, fluently",
            "Ünïcödé ăâîșț",
            "Καλημέρα κόσμε",
            "Добрый день",
            "שלום עולם",
            "مرحبا بالعالم",
            "السلام عليكم",
            "नमस्ते दुनिया",
            "สวัสดีชาวโลก",
            "日本語のテキスト",
            "中文文本",
            "한국어 텍스트",
        )

        /** Marks of direction, which text can be given but does not show. */
        const val MARKS = "\u200E\u200F"

        /** Two fonts of ten letters or so, in a file that is written anew at its end. */
        const val MAX_ADDED_BYTES = 12_000
    }
}
