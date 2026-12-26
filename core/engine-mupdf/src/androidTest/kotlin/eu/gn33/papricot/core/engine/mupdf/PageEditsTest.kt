// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.engine.PagesDocument
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** What changing pages writes into the file itself, which readers other than the app see (docs/adr/0064-page-changes.md). */
@RunWith(AndroidJUnit4::class)
class PageEditsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val bytes = instrumentation.context.assets.open(PagesDocument.ASSET).use { it.readBytes() }
    private val opened = mutableListOf<PDFDocument>()

    private fun open(bytes: ByteArray = this.bytes): PDFDocument {
        MuPdfDocumentEngine.loadNativeLibrary()
        return (Document.openDocument(bytes, "application/pdf") as PDFDocument).also(opened::add)
    }

    @After
    fun closeDocuments() = opened.forEach { it.destroy() }

    /** Makes [edit] as a session does. */
    private fun PDFDocument.make(edit: DocumentEdit.PagesEdit) =
        DocumentJournal(this, appendable = true).edit(edit, FormScripts.Off, countPages()) { error("No page is needed") }

    private fun PDFDocument.at(vararg path: String): PDFObject = path.fold(trailer) { value, key -> value.get(key) }

    private fun PDFObject.texts(): List<String> = itemTexts().orEmpty()

    private fun pages(vararg indexes: Int) = indexes.map(::PageIndex)

    @Test
    fun onlyTheListsThatChangeAreWrittenAgain() {
        val document = open()
        document.make(DocumentEdit.MovePages(pages(4), before = 1))
        assertThat(document.at("Root", "Pages", "Kids").texts()).containsExactly("3 0 R", "13 0 R", "4 0 R").inOrder()
        val first = document.newIndirect(3, 0)
        assertThat(first.get("Kids").texts()).containsExactly("10 0 R", "14 0 R", "11 0 R", "12 0 R").inOrder()
        assertThat(first.get("Count").asInteger()).isEqualTo(4)
        assertThat(document.newIndirect(4, 0).get("Count").asInteger()).isEqualTo(2)
        assertThat(document.countPages()).isEqualTo(PagesDocument.WORDS.size)
        // What the page had from the nodes it left is its own now.
        val moved = document.newIndirect(14, 0)
        assertThat(moved.get("Parent").text()).isEqualTo("3 0 R")
        assertThat(moved.get("CropBox").texts()).containsExactly("0", "0", "300", "200").inOrder()
        assertThat(moved.get("Rotate").asInteger()).isEqualTo(90)
    }

    /** A page moved under nodes with a crop box and a rotation has neither, and must not get them. */
    @Test
    fun aPageDoesNotGetWhatItHadNot() {
        val document = open()
        document.make(DocumentEdit.MovePages(pages(0), before = 6))
        val moved = document.newIndirect(10, 0)
        assertThat(moved.get("Parent").text()).isEqualTo("5 0 R")
        assertThat(moved.get("Rotate").asInteger()).isEqualTo(0)
        assertThat(moved.get("CropBox").texts()).isEqualTo(moved.get("MediaBox").texts())
    }

    @Test
    fun aNodeLeftWithoutPagesGoes() {
        val document = open()
        document.make(DocumentEdit.DeletePages(pages(6)))
        assertThat(document.newIndirect(4, 0).get("Kids").texts()).containsExactly("14 0 R", "15 0 R")
        document.make(DocumentEdit.DeletePages(pages(0, 1, 2)))
        assertThat(document.at("Root", "Pages", "Kids").texts()).containsExactly("13 0 R", "4 0 R").inOrder()
        assertThat(document.countPages()).isEqualTo(3)
    }

    @Test
    fun whatLedToADeletedPageIsGoneFromTheFile() {
        val document = open()
        document.make(DocumentEdit.DeletePages(pages(3, 4)))
        assertThat(document.at("Root", "OpenAction").isNull).isTrue()
        // Of two lists of names, the one with none left goes; the other is as it was.
        assertThat(document.at("Root", "Names", "Dests", "Kids").texts()).containsExactly("91 0 R")
        assertThat(document.at("Root", "AcroForm", "Fields").texts()).containsExactly("50 0 R", "51 0 R")
        assertThat(document.newIndirect(51, 0).get("Kids").texts()).containsExactly("52 0 R")
        assertThat(document.at("Root", "StructTreeRoot", "ParentTree", "Kids").texts()).containsExactly("92 0 R")
        assertThat(document.newIndirect(71, 0).get("K").texts()).containsExactly("72 0 R", "73 0 R").inOrder()
        assertThat(document.at("Root", "StructTreeRoot", "IDTree").isNull).isTrue()
        // Nothing that still refers to them holds what they said.
        for (number in listOf(13, 14, 53, 54, 55, 56, 74)) {
            assertWithMessage("object $number").that(document.newIndirect(number, 0).contentText()).isEqualTo("<<>>")
        }
    }

    @Test
    fun anAnnotationOnTwoPagesStaysWithTheOneLeft() {
        val document = open(changed("/Annots [42 0 R 50 0 R 52 0 R]", "/Annots [60 0 R 50 0 R 52 0 R]"))
        document.make(DocumentEdit.DeletePages(pages(2)))
        assertThat(document.newIndirect(60, 0).get("Subtype").text()).isEqualTo("/Square")
        assertThat(document.newIndirect(61, 0).contentText()).isEqualTo("<<>>")
    }

    @Test
    fun aNameListThatLosesItsFirstOrLastNameSaysSo() {
        val document = open()
        document.make(DocumentEdit.DeletePages(pages(6)))
        val names = document.newIndirect(91, 0)
        assertThat(names.get("Names").size()).isEqualTo(4)
        assertThat(names.get("Limits").texts()).containsExactly("(second)", "(third)").inOrder()
    }

    @Test
    fun namedDestinationsInADictionaryFollowToo() {
        val document = open(changed("/Names << /Dests << /Kids [90 0 R 91 0 R] >> >>", "/Dests << /fourth [13 0 R /Fit]/last [6 /Fit]>>"))
        document.make(DocumentEdit.DeletePages(pages(3)))
        val names = document.at("Root", "Dests")
        assertThat(names.get("fourth").isNull).isTrue()
        assertThat(names.get("last").get(0).text()).isEqualTo("16 0 R")
        // The outline's entry under that name is gone, and the heading's count with it.
        assertThat(document.newIndirect(32, 0).get("Count").asInteger()).isEqualTo(1)
        assertThat(document.at("Root", "Outlines", "Count").asInteger()).isEqualTo(4)
    }

    @Test
    fun aCopiedPageIsNotInTheStructureAndItsButtonsAreItsOwn() {
        val document = open()
        document.make(DocumentEdit.DuplicatePages(pages(4)))
        val copy = document.findPage(5)
        assertThat(copy.get("StructParents").isNull).isTrue()
        assertThat(copy.get("Contents").text()).isEqualTo(document.findPage(4).get("Contents").text())
        assertThat(document.at("Root", "AcroForm", "Fields").size()).isEqualTo(6)
        val button = (0 until 3).map { copy.get("Annots").get(it) }.single { it.get("FT").isNamed("Btn") }
        assertThat(button.get("P").text()).isEqualTo(copy.text())
        val look = button.get("AP").get("N").get("Yes")
        assertThat(look.asIndirect()).isNotEqualTo(58)
        assertThat(String(look.readStream())).isEqualTo(String(document.newIndirect(58, 0).readStream()))
        assertThat(document.newIndirect(55, 0).get("Kids").size()).isEqualTo(2)
    }

    /** Some apps list a widget in its field without telling the widget so (`form-mod1.pdf` in the corpus). */
    @Test
    fun aWidgetThatDoesNotNameItsFieldIsCopiedAndDeletedWithIt() {
        val document = open(changed(" /Parent 51 0 R >>", " >>"))
        document.make(DocumentEdit.DuplicatePages(pages(4)))
        val copy = document.findPage(5).get("Annots").let { list -> (0 until list.size()).map(list::get) }
            .single { it.get("Rect").texts() == document.newIndirect(53, 0).get("Rect").texts() }
        val field = copy.get("Parent")
        assertThat(field.get("T").asString()).isEqualTo("email 2")
        assertThat(field.get("Kids").texts()).containsExactly(copy.text())
        assertThat(document.at("Root", "AcroForm", "Fields").texts()).contains(field.text())
        document.make(DocumentEdit.DeletePages(pages(4)))
        assertThat(document.newIndirect(51, 0).get("Kids").texts()).containsExactly("52 0 R")
    }

    /** The same page twice in the tree is one object, of which only the one asked for turns. */
    @Test
    fun aPageInTwoPlacesTurnsInOne() {
        val document = open(changed("/Kids [10 0 R 11 0 R 12 0 R]", "/Kids [10 0 R 10 0 R 12 0 R]"))
        document.make(DocumentEdit.RotatePages(pages(1), quarterTurns = 1))
        assertThat(document.findPage(0).get("Rotate").isNull).isTrue()
        assertThat(document.findPage(1).get("Rotate").asInteger()).isEqualTo(90)
        document.make(DocumentEdit.DeletePages(pages(0)))
        assertThat(document.findPage(0).get("Rotate").asInteger()).isEqualTo(90)
    }

    /** A form that lists no fields still shows them on its pages, and keeps what they are drawn with. */
    @Test
    fun aFormThatListsNoFieldsStaysWithThePagesLeft() {
        val document = open(changed("/Fields [", "/Feilds ["))
        document.make(DocumentEdit.DeletePages(pages(4)))
        assertThat(document.at("Root", "AcroForm", "DA").isNull).isFalse()
    }

    /** A page tree that is no tree is refused, and the document stays as it was, to be read on. */
    @Test
    fun aBrokenPageTreeIsRefusedAndStaysAsItWas() {
        val broken = listOf(
            changed("/Kids [16 0 R] /Count 1", "/Kids [ 4 0 R] /Count 1"),
            changed("/Kids [16 0 R] /Count 1", "/Kids [ 5 0 R] /Count 1"),
            changed("/Kids [3 0 R 13 0 R 4 0 R]", "/Kids [3 0 R 13 0 R 3 0 R]"),
            changed("/Kids [10 0 R 11 0 R 12 0 R]", "/Kids [10 0 R 11 0 R 99 0 R]"),
        )
        val edits = listOf(
            DocumentEdit.MovePages(pages(0), before = 2),
            DocumentEdit.DeletePages(pages(1)),
            DocumentEdit.DuplicatePages(pages(0)),
            DocumentEdit.RotatePages(pages(0), quarterTurns = 1),
        )
        for ((index, bytes) in broken.withIndex()) {
            for (edit in edits) {
                val document = open(bytes)
                val nodes = { listOf(2, 3, 4, 5, 10).map { document.newIndirect(it, 0).contentText() } }
                val before = nodes()
                val outcome = runCatching { document.make(edit) }
                outcome.exceptionOrNull()?.let {
                    assertWithMessage("$index $edit").that(it).isInstanceOf(DocumentDamagedException::class.java)
                    assertWithMessage("$index $edit").that(nodes()).isEqualTo(before)
                }
                assertWithMessage("$index $edit").that(document.findPage(0).get("Type").isNamed("Page")).isTrue()
            }
        }
    }

    /** The file with [text] replaced by [other]. */
    private fun changed(text: String, other: String): ByteArray {
        val content = String(bytes, Charsets.ISO_8859_1)
        assertThat(content).contains(text)
        return content.replace(text, other).toByteArray(Charsets.ISO_8859_1)
    }

    /** What is deleted cannot be read out of the saved file, and what stays keeps its numbers. */
    @Test
    fun aDeletedPageIsNotInTheSavedFile() {
        val document = open()
        val journal = DocumentJournal(document, appendable = true)
        journal.edit(DocumentEdit.DeletePages(pages(4)), FormScripts.Off, document.countPages()) { error("No page is needed") }
        journal.edit(
            DocumentEdit.InsertBlankPage(0, PageSize(100f, 100f)),
            FormScripts.Off,
            document.countPages()
        ) { error("No page is needed") }
        assertThat(journal.savesWithoutRemains).isTrue()
        val file = File.createTempFile("deleted", ".pdf", instrumentation.targetContext.cacheDir)
        try {
            val access = RandomAccessFile(file, "rw")
            FileDescriptorFile(file.name, access.fd, access).use { target ->
                val report = journal.writing { DocumentWriter.write(document, target, journal.appendable, journal.savesWithoutRemains) }
                assertThat(report.incremental).isFalse()
            }
            val written = String(file.readBytes(), Charsets.ISO_8859_1)
            assertThat(written).contains("(Page four)")
            for (said in listOf("(Page five)", "(Paris)")) assertThat(written).doesNotContain(said)
            val reopened = open(file.readBytes())
            assertThat(reopened.wasRepaired()).isFalse()
            assertThat(reopened.findPage(4).asIndirect()).isEqualTo(13)
        } finally {
            file.delete()
        }
        // Writing it left the edits as they were, to be taken back one by one.
        journal.undo()
        assertThat(document.countPages()).isEqualTo(6)
        journal.undo()
        assertThat(journal.savesWithoutRemains).isFalse()
        assertThat((0 until 7).map { document.findPage(it).asIndirect() }).containsExactlyElementsIn(10..16).inOrder()
        assertThat(String(document.findPage(4).get("Contents").readStream())).contains("(Page five)")
    }
}
