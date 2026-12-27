// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import eu.gn33.papricot.core.model.WidgetId
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32

class EditLogFormatTest {
    private val header = EditLogFormat.Header("content://documents/1", FileFingerprint(1234, 5678, "edges"), appVersion = 42)

    private fun logOf(vararg steps: EditStep): ByteArray = ByteArrayOutputStream().apply {
        write(EditLogFormat.header(header))
        for (step in steps) write(stepOf(step))
    }.toByteArray()

    private fun stepOf(step: EditStep) = EditLogFormat.step(step) { source ->
        assertThat(source).isSameInstanceAs(HELD)
        "held.pdf"
    }

    private fun read(bytes: ByteArray) = EditLogFormat.read(ByteArrayInputStream(bytes)) { name ->
        assertThat(name).isEqualTo("held.pdf")
        HELD
    }

    @Test
    fun everyStepAndEveryValueReadsBackAsWritten() {
        val log = read(logOf(*EVERY_STEP.toTypedArray()))!!
        assertThat(log.header).isEqualTo(header)
        assertThat(log.steps).containsExactlyElementsIn(EVERY_STEP).inOrder()
    }

    @Test
    fun aPasswordFieldsValueIsNeverWritten() {
        val password = EditStep.Edit(DocumentEdit.FillField(PageIndex(0), WidgetId(15), "4711", isPassword = true))
        assertThrows(IllegalArgumentException::class.java) { stepOf(password) }
    }

    @Test
    fun whatTheReaderAnsweredAFormsScriptsIsKept() {
        val step = EditStep.Edit(DocumentEdit.FillField(PageIndex(0), WidgetId(21), "Noa"), answers = ScriptButton.entries)
        assertThat(read(logOf(step))!!.steps).containsExactly(step)
    }

    @Test
    fun aFileWithoutALastChangeTimeReadsBackWithout() {
        val unknown = header.copy(fingerprint = FileFingerprint(1, null, ""))
        val bytes = EditLogFormat.header(unknown)
        assertThat(read(bytes)!!.header).isEqualTo(unknown)
    }

    @Test
    fun textLongerThanWriteUtfTakesIsKept() {
        val long = "é".repeat(AnnotationContent.MAX_TEXT)
        val step = EditStep.Edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE.copy(text = long, author = "")))
        assertThat(read(logOf(step))!!.steps).containsExactly(step)
    }

    @Test
    fun aStepCutShortByACrashEndsTheLogBeforeIt() {
        val whole = logOf(FIRST, EditStep.Undo)
        val withCut = whole + stepOf(SECOND).let { it.copyOf(it.size - 3) }
        assertThat(read(withCut)!!.steps).containsExactly(FIRST, EditStep.Undo).inOrder()
        // Cut inside the length or checksum, too.
        assertThat(read(whole + byteArrayOf(0, 0))!!.steps).containsExactly(FIRST, EditStep.Undo).inOrder()
    }

    @Test
    fun aDamagedStepEndsTheLogBeforeIt() {
        val bytes = logOf(FIRST, SECOND, EditStep.Redo)
        val secondStarts = logOf(FIRST).size
        bytes[secondStarts + RECORD_HEADER_BYTES + 2] = (bytes[secondStarts + RECORD_HEADER_BYTES + 2] + 1).toByte()
        assertThat(read(bytes)!!.steps).containsExactly(FIRST)
    }

    @Test
    fun aDamagedOrForeignHeaderIsNoLog() {
        val damaged = logOf(FIRST).also { it[RECORD_HEADER_BYTES] = 0 }
        assertThat(read(damaged)).isNull()
        assertThat(read(ByteArray(0))).isNull()
        assertThat(read("%PDF-1.7\n".encodeToByteArray())).isNull()
    }

    @Test
    fun anotherVersionOfTheFormatIsNotRead() {
        val bytes = logOf(FIRST)
        // The version follows the magic number in the header's payload; its checksum must change with it.
        val payload = bytes.copyOfRange(RECORD_HEADER_BYTES, EditLogFormat.header(header).size)
        payload[VERSION_LAST_BYTE] = (payload[VERSION_LAST_BYTE] + 1).toByte()
        val record = ByteArrayOutputStream().apply {
            val out = DataOutputStream(this)
            out.writeInt(payload.size)
            out.writeInt(CRC32().apply { update(payload) }.value.toInt())
            out.write(payload)
        }.toByteArray()
        assertThat(read(record)).isNull()
    }

    private companion object {
        /** A record's length and checksum. */
        const val RECORD_HEADER_BYTES = 8

        /** The last byte of the format's version in a header's payload, after the four of the magic number. */
        const val VERSION_LAST_BYTE = 7

        val NOTE = AnnotationContent(AnnotationKind.Text, Rect(10f, 20f, 30f, 40f), color = 0xFFCC00, text = "A note", author = "Ana")

        /** A file whose pages an edit puts in. */
        val HELD = ByteArraySource("pages.pdf", ByteArray(3))

        val FIRST = EditStep.Edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE), added = AnnotationId(17))
        val MARKED = DocumentEdit.RedactionArea(
            PageIndex(0),
            listOf(Quad(Point(1f, 2f), Point(3f, 2f), Point(1f, 4.5f), Point(3f, 4.5f))),
        )
        val SECOND = EditStep.Edit(DocumentEdit.DeleteAnnotations(PageIndex(3), listOf(AnnotationId(17))))

        val EVERY_VALUE = AnnotationContent(
            kind = AnnotationKind.Ink,
            bounds = Rect(-1.5f, 2.25f, 300f, 400.125f),
            color = 0x123456,
            interiorColor = null,
            opacity = 0.5f,
            borderWidth = 2.5f,
            text = "Ünïcödé, עברית and 漢字 😀",
            author = "",
            inReplyTo = AnnotationId(9),
            quads = listOf(Quad(Point(1f, 2f), Point(3f, 4f), Point(5f, 6f), Point(7f, 8f))),
            ink = listOf(listOf(Point(1f, 1f), Point(2f, 2f)), emptyList(), listOf(Point(3f, 3f))),
            vertices = listOf(Point(9f, 9f)),
            textStyle = PageTextStyle(PageFont.Added("0a1b"), bold = true, italic = true, TextAlignment.Center),
            line = LineSegment(Point(0f, 0f), Point(10f, 10f)),
            lineStart = LineEnding.ReversedClosedArrow,
            lineEnd = LineEnding.Slash,
            cloudiness = 1.5f,
            outline = listOf(listOf(Point(0.5f, 0.5f), Point(2.5f, 0.5f), Point(1.5f, 3f)), emptyList()),
            fontSize = 14.5f,
            callout = Point(-3f, 7.75f),
            icon = NoteIcon.NewParagraph,
            state = NoteState.Cancelled,
        )

        val EVERY_STEP: List<EditStep> = listOf(
            FIRST,
            EditStep.Edit(DocumentEdit.AddAnnotation(PageIndex(2), EVERY_VALUE), added = AnnotationId(Int.MAX_VALUE)),
            EditStep.Edit(
                DocumentEdit.ChangeAnnotation(PageIndex(1), AnnotationId(5), EVERY_VALUE.copy(interiorColor = 0xFFFFFF, line = null))
            ),
            SECOND,
            EditStep.Edit(
                DocumentEdit.MoveAnnotations(
                    PageIndex(1),
                    listOf(AnnotationId(3), AnnotationId(4)),
                    Placement(Rect(0f, 0f, 10f, 10f), Rect(5f, 5f, 25f, 15f)),
                ),
            ),
            EditStep.Edit(DocumentEdit.RestyleAnnotations(PageIndex(0), listOf(AnnotationId(3)), color = 0xABCDEF, opacity = 0.25f)),
            EditStep.Edit(DocumentEdit.RestyleAnnotations(PageIndex(0), listOf(AnnotationId(3)), opacity = 1f)),
            EditStep.Edit(DocumentEdit.EraseInk(PageIndex(4), listOf(Point(1f, 2f), Point(3.5f, -4f)), radius = 6.25f)),
            EditStep.Edit(DocumentEdit.FlattenAnnotations(PageIndex(2), listOf(AnnotationId(8), AnnotationId(9)))),
            EditStep.Edit(DocumentEdit.FlattenAllAnnotations),
            EditStep.Edit(DocumentEdit.ResetForm),
            EditStep.Edit(DocumentEdit.SetDetails("A title 📚", "", "כותרת", "one, two")),
            EditStep.Edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.Scripts, HiddenData.EarlierVersions))),
            EditStep.Edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet())),
            EditStep.Edit(DocumentEdit.MarkForRedaction(listOf(DocumentEdit.RedactionArea(PageIndex(2)), MARKED))),
            EditStep.Edit(DocumentEdit.ApplyRedactions()),
            EditStep.Edit(DocumentEdit.ApplyRedactions(titles = true, hidden = setOf(HiddenData.Details, HiddenData.Links))),
            EditStep.Edit(DocumentEdit.FlattenForm),
            EditStep.Edit(DocumentEdit.MovePages(listOf(PageIndex(4), PageIndex(1)), before = 7)),
            EditStep.Edit(DocumentEdit.RotatePages(listOf(PageIndex(2)), quarterTurns = 3)),
            EditStep.Edit(DocumentEdit.DeletePages(listOf(PageIndex(0), PageIndex(5)))),
            EditStep.Edit(DocumentEdit.DuplicatePages(listOf(PageIndex(3))), copied = listOf(40, 41, 45)),
            EditStep.Edit(DocumentEdit.InsertPages(HELD, count = 3, before = 2), copied = listOf(40, 41)),
            EditStep.Edit(DocumentEdit.InsertBlankPage(before = 2, PageSize(612f, 792.5f))),
            EditStep.Edit(
                DocumentEdit.AddStamp(
                    PageIndex(1),
                    Rect(10f, 20f, 154f, 80f),
                    Stamp.Words("SBDraft", "טיוטה", "17 déc. 2026", 0x1565C0),
                    "Dana"
                ),
                added = AnnotationId(12),
            ),
            EditStep.Edit(
                DocumentEdit.AddStamp(PageIndex(0), Rect(0f, 0f, 30f, 10f), Stamp.Picture(byteArrayOf(0x89.toByte(), 1, 2, 3))),
                added = AnnotationId(13),
            ),
            EditStep.Edit(
                DocumentEdit.AddStamp(
                    PageIndex(0),
                    Rect(0f, 0f, 30f, 10f),
                    Stamp.Signature(byteArrayOf(0x89.toByte(), 4, 5), "חתימה", "25 déc. 2026", 0x1A3E9C),
                ),
                added = AnnotationId(14),
            ),
            EditStep.Edit(
                DocumentEdit.AddOutlineEntries(
                    "Bookmarks · סימניות",
                    listOf(DocumentEdit.OutlineEntry("Intro", PageIndex(0)), DocumentEdit.OutlineEntry("第二章 😀", PageIndex(41))),
                ),
            ),
            EditStep.Edit(DocumentEdit.FillField(PageIndex(2), WidgetId(17), "Zoë 😀\nשלום")),
            EditStep.Edit(DocumentEdit.ToggleField(PageIndex(0), WidgetId(24))),
            EditStep.Edit(DocumentEdit.ChooseOptions(PageIndex(1), WidgetId(36), listOf("Olives", "Zoë 😀"))),
            EditStep.Edit(DocumentEdit.ChooseOptions(PageIndex(1), WidgetId(36), emptyList())),
            EditStep.Undo,
            EditStep.Redo,
            EditStep.SavedAside,
        )
    }
}
