// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.HiddenData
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
import java.io.DataInput
import java.io.DataOutput
import java.io.IOException

private const val EDIT_ADD = 1
private const val EDIT_CHANGE = 2
private const val EDIT_DELETE = 3
private const val EDIT_MOVE = 4
private const val EDIT_RESTYLE = 5
private const val EDIT_ERASE = 6
private const val EDIT_FLATTEN = 7
private const val EDIT_FLATTEN_ALL = 8
private const val EDIT_OUTLINE = 9
private const val EDIT_STAMP = 10
private const val EDIT_FILL = 11
private const val EDIT_TOGGLE = 12
private const val EDIT_CHOOSE = 13
private const val EDIT_RESET_FORM = 14
private const val EDIT_FLATTEN_FORM = 15
private const val EDIT_MOVE_PAGES = 16
private const val EDIT_ROTATE_PAGES = 17
private const val EDIT_DELETE_PAGES = 18
private const val EDIT_DUPLICATE_PAGES = 19
private const val EDIT_BLANK_PAGE = 20
private const val EDIT_INSERT_PAGES = 21
private const val EDIT_DETAILS = 22
private const val EDIT_HIDDEN_DATA = 23
private const val EDIT_REDACT = 24
private const val EDIT_MARK = 25
private const val STAMP_WORDS = 1
private const val STAMP_PICTURE = 2
private const val STAMP_SIGNATURE = 3

/**
 * Writes the values of a log record ([EditLogFormat]); [EditReader] reads them in the same order. [hold] keeps a file whose
 * pages an edit puts in, and says by what name.
 */
internal class EditWriter(private val output: DataOutput, private val hold: (DocumentSource) -> String) : DataOutput by output {
    fun edit(edit: DocumentEdit) {
        when (edit) {
            is DocumentEdit.AddAnnotation -> {
                writeByte(EDIT_ADD)
                writeInt(edit.page.value)
                content(edit.content)
            }
            is DocumentEdit.AddStamp -> {
                writeByte(EDIT_STAMP)
                writeInt(edit.page.value)
                rect(edit.bounds)
                stamp(edit.stamp)
                text(edit.author)
            }
            is DocumentEdit.ChangeAnnotation -> {
                writeByte(EDIT_CHANGE)
                writeInt(edit.page.value)
                writeInt(edit.id.value)
                content(edit.content)
            }
            is DocumentEdit.DeleteAnnotations -> annotations(EDIT_DELETE, edit.page, edit.ids)
            is DocumentEdit.MoveAnnotations -> {
                annotations(EDIT_MOVE, edit.page, edit.ids)
                rect(edit.placement.from)
                rect(edit.placement.to)
            }
            is DocumentEdit.RestyleAnnotations -> {
                annotations(EDIT_RESTYLE, edit.page, edit.ids)
                nullableInt(edit.color)
                writeBoolean(edit.opacity != null)
                edit.opacity?.let(::writeFloat)
            }
            is DocumentEdit.EraseInk -> {
                writeByte(EDIT_ERASE)
                writeInt(edit.page.value)
                list(edit.path, ::point)
                writeFloat(edit.radius)
            }
            is DocumentEdit.FlattenAnnotations -> annotations(EDIT_FLATTEN, edit.page, edit.ids)
            DocumentEdit.FlattenAllAnnotations, DocumentEdit.ResetForm, DocumentEdit.FlattenForm -> writeByte(kindOfEveryPage(edit))
            is DocumentEdit.AddOutlineEntries, is DocumentEdit.SetDetails, is DocumentEdit.RemoveHiddenData,
            is DocumentEdit.MarkForRedaction, is DocumentEdit.ApplyRedactions,
            -> besidesPages(edit)
            is DocumentEdit.FieldEdit -> field(edit)
            is DocumentEdit.PagesEdit -> pages(edit)
        }
    }

    /** An edit of what the document holds besides its pages. */
    private fun besidesPages(edit: DocumentEdit) {
        when (edit) {
            is DocumentEdit.AddOutlineEntries -> {
                writeByte(EDIT_OUTLINE)
                text(edit.heading)
                list(edit.entries) { entry ->
                    text(entry.title)
                    writeInt(entry.page.value)
                }
            }
            is DocumentEdit.SetDetails -> {
                writeByte(EDIT_DETAILS)
                listOf(edit.title, edit.author, edit.subject, edit.keywords).forEach(::text)
            }
            is DocumentEdit.RemoveHiddenData -> {
                writeByte(EDIT_HIDDEN_DATA)
                hiddenData(edit.kinds)
            }
            is DocumentEdit.MarkForRedaction -> {
                writeByte(EDIT_MARK)
                list(edit.areas) { area ->
                    writeInt(area.page.value)
                    list(area.quads, quad)
                }
            }
            is DocumentEdit.ApplyRedactions -> {
                writeByte(EDIT_REDACT)
                writeBoolean(edit.titles)
                hiddenData(edit.hidden)
            }
            else -> error("Not an edit besides the pages: $edit")
        }
    }

    private fun annotations(kind: Int, page: PageIndex, ids: List<AnnotationId>) {
        writeByte(kind)
        writeInt(page.value)
        list(ids) { writeInt(it.value) }
    }

    /** The pages, then what the edit says besides. */
    private fun pages(edit: DocumentEdit.PagesEdit) {
        writeByte(
            when (edit) {
                is DocumentEdit.MovePages -> EDIT_MOVE_PAGES
                is DocumentEdit.RotatePages -> EDIT_ROTATE_PAGES
                is DocumentEdit.DeletePages -> EDIT_DELETE_PAGES
                is DocumentEdit.DuplicatePages -> EDIT_DUPLICATE_PAGES
                is DocumentEdit.InsertBlankPage -> EDIT_BLANK_PAGE
                is DocumentEdit.InsertPages -> EDIT_INSERT_PAGES
            }
        )
        list(edit.pages) { writeInt(it.value) }
        when (edit) {
            is DocumentEdit.MovePages -> writeInt(edit.before)
            is DocumentEdit.RotatePages -> writeInt(edit.quarterTurns)
            is DocumentEdit.InsertBlankPage -> {
                writeInt(edit.before)
                writeFloat(edit.size.width)
                writeFloat(edit.size.height)
            }
            is DocumentEdit.InsertPages -> {
                text(hold(edit.file))
                writeInt(edit.count)
                writeInt(edit.before)
            }
            is DocumentEdit.DeletePages, is DocumentEdit.DuplicatePages -> Unit
        }
    }

    private fun field(edit: DocumentEdit.FieldEdit) {
        // What a password field holds is never kept outside the document (docs/adr/0049-forms-in-the-engine.md).
        require((edit as? DocumentEdit.FillField)?.isPassword != true) { "A password field's value is never written" }
        writeByte(
            when (edit) {
                is DocumentEdit.FillField -> EDIT_FILL
                is DocumentEdit.ChooseOptions -> EDIT_CHOOSE
                is DocumentEdit.ToggleField -> EDIT_TOGGLE
            }
        )
        writeInt(edit.page.value)
        writeInt(edit.widget.value)
        when (edit) {
            is DocumentEdit.FillField -> text(edit.value)
            is DocumentEdit.ChooseOptions -> list(edit.values) { text(it) }
            is DocumentEdit.ToggleField -> Unit
        }
    }

    private fun stamp(stamp: Stamp) {
        when (stamp) {
            is Stamp.Words -> {
                writeByte(STAMP_WORDS)
                text(stamp.name)
                text(stamp.title)
                text(stamp.detail)
                writeInt(stamp.color)
            }
            is Stamp.Picture -> {
                writeByte(STAMP_PICTURE)
                bytes(stamp.image)
            }
            is Stamp.Signature -> {
                writeByte(STAMP_SIGNATURE)
                bytes(stamp.image)
                text(stamp.title)
                text(stamp.date)
                writeInt(stamp.color)
            }
        }
    }

    private fun bytes(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }

    private val quad: (Quad) -> Unit = { quad ->
        listOf(quad.upperLeft, quad.upperRight, quad.lowerLeft, quad.lowerRight).forEach(::point)
    }

    private fun content(content: AnnotationContent) = with(content) {
        // By name, so a kind added to the enum or moved within it does not change what is read.
        text(kind.name)
        rect(bounds)
        nullableInt(color)
        nullableInt(interiorColor)
        writeFloat(opacity)
        writeFloat(borderWidth)
        text(text)
        text(author)
        writeInt(inReplyTo?.value ?: 0)
        list(quads, quad)
        list(ink) { stroke -> list(stroke, ::point) }
        list(vertices, ::point)
        writeBoolean(line != null)
        line?.let {
            point(it.start)
            point(it.end)
        }
        text(lineStart.name)
        text(lineEnd.name)
        writeFloat(cloudiness)
        list(outline) { shape -> list(shape, ::point) }
        writeFloat(fontSize)
        writeBoolean(callout != null)
        callout?.let(::point)
        text(icon.name)
        text(state?.name.orEmpty())
        writeBoolean(textStyle != null)
        textStyle?.let { textStyle(it) }
    }

    private fun rect(rect: Rect) {
        writeFloat(rect.left)
        writeFloat(rect.top)
        writeFloat(rect.right)
        writeFloat(rect.bottom)
    }

    private fun point(point: Point) {
        writeFloat(point.x)
        writeFloat(point.y)
    }

    fun <T> list(items: List<T>, write: (T) -> Unit) {
        writeInt(items.size)
        for (item in items) write(item)
    }

    /** As UTF-8 after its length in bytes: `writeUTF` takes at most 65,535 bytes. */
    fun text(text: String) {
        val bytes = text.encodeToByteArray()
        writeInt(bytes.size)
        write(bytes)
    }

    private fun nullableInt(value: Int?) {
        writeBoolean(value != null)
        if (value != null) writeInt(value)
    }

    fun nullableLong(value: Long?) {
        writeBoolean(value != null)
        if (value != null) writeLong(value)
    }
}

/**
 * Reads what [EditWriter] wrote. Throws [IOException] for values that cannot be, and [IllegalArgumentException] for
 * values the model refuses.
 */
internal class EditReader(private val input: DataInput, private val held: (name: String) -> DocumentSource) : DataInput by input {
    fun edit(): DocumentEdit = when (val kind = readByte().toInt()) {
        EDIT_ADD -> DocumentEdit.AddAnnotation(PageIndex(readInt()), content())
        // In the order written: page, box, stamp, author.
        EDIT_STAMP -> DocumentEdit.AddStamp(PageIndex(readInt()), rect(), stamp(), text())
        EDIT_CHANGE -> DocumentEdit.ChangeAnnotation(PageIndex(readInt()), AnnotationId(readInt()), content())
        EDIT_DELETE -> DocumentEdit.DeleteAnnotations(PageIndex(readInt()), ids())
        EDIT_MOVE -> DocumentEdit.MoveAnnotations(PageIndex(readInt()), ids(), Placement(rect(), rect()))
        EDIT_RESTYLE -> DocumentEdit.RestyleAnnotations(
            PageIndex(readInt()),
            ids(),
            color = nullableInt(),
            opacity = if (readBoolean()) readFloat() else null,
        )
        EDIT_ERASE -> DocumentEdit.EraseInk(PageIndex(readInt()), list(::point), readFloat())
        EDIT_FLATTEN -> DocumentEdit.FlattenAnnotations(PageIndex(readInt()), ids())
        EDIT_FLATTEN_ALL, EDIT_RESET_FORM, EDIT_FLATTEN_FORM, EDIT_DETAILS, EDIT_HIDDEN_DATA, EDIT_MARK, EDIT_REDACT -> wholeDocument(kind)
        EDIT_OUTLINE -> DocumentEdit.AddOutlineEntries(text(), list { DocumentEdit.OutlineEntry(text(), PageIndex(readInt())) })
        EDIT_FILL, EDIT_TOGGLE, EDIT_CHOOSE -> field(kind)
        else -> pages(kind)
    }

    private fun pages(kind: Int): DocumentEdit.PagesEdit {
        if (kind !in EDIT_MOVE_PAGES..EDIT_INSERT_PAGES) throw IOException("Unknown edit $kind")
        val pages = list { PageIndex(readInt()) }
        return when (kind) {
            EDIT_MOVE_PAGES -> DocumentEdit.MovePages(pages, before = readInt())
            EDIT_ROTATE_PAGES -> DocumentEdit.RotatePages(pages, quarterTurns = readInt())
            EDIT_DELETE_PAGES -> DocumentEdit.DeletePages(pages)
            EDIT_DUPLICATE_PAGES -> DocumentEdit.DuplicatePages(pages)
            EDIT_INSERT_PAGES -> DocumentEdit.InsertPages(held(text()), count = readInt(), before = readInt())
            else -> DocumentEdit.InsertBlankPage(before = readInt(), PageSize(readFloat(), readFloat()))
        }
    }

    private fun wholeDocument(kind: Int): DocumentEdit = when (kind) {
        EDIT_DETAILS -> DocumentEdit.SetDetails(text(), text(), text(), text())
        EDIT_HIDDEN_DATA -> DocumentEdit.RemoveHiddenData(hiddenData())
        EDIT_MARK -> DocumentEdit.MarkForRedaction(list { DocumentEdit.RedactionArea(PageIndex(readInt()), list(quad)) })
        EDIT_REDACT -> DocumentEdit.ApplyRedactions(titles = readBoolean(), hidden = hiddenData())
        EDIT_RESET_FORM -> DocumentEdit.ResetForm
        EDIT_FLATTEN_FORM -> DocumentEdit.FlattenForm
        else -> DocumentEdit.FlattenAllAnnotations
    }

    private fun field(kind: Int): DocumentEdit.FieldEdit {
        val page = PageIndex(readInt())
        val widget = WidgetId(readInt())
        return when (kind) {
            EDIT_FILL -> DocumentEdit.FillField(page, widget, text())
            EDIT_CHOOSE -> DocumentEdit.ChooseOptions(page, widget, list { text() })
            else -> DocumentEdit.ToggleField(page, widget)
        }
    }

    private val quad: () -> Quad = { Quad(point(), point(), point(), point()) }

    private fun content(): AnnotationContent = AnnotationContent(
        kind = AnnotationKind.valueOf(text()),
        bounds = rect(),
        color = nullableInt(),
        interiorColor = nullableInt(),
        opacity = readFloat(),
        borderWidth = readFloat(),
        text = text(),
        author = text(),
        inReplyTo = readInt().takeIf { it != 0 }?.let(::AnnotationId),
        quads = list(quad),
        ink = list { list(::point) },
        vertices = list(::point),
        line = if (readBoolean()) LineSegment(point(), point()) else null,
        lineStart = LineEnding.valueOf(text()),
        lineEnd = LineEnding.valueOf(text()),
        cloudiness = readFloat(),
        outline = list { list(::point) },
        fontSize = readFloat(),
        callout = if (readBoolean()) point() else null,
        icon = NoteIcon.valueOf(text()),
        state = text().takeIf { it.isNotEmpty() }?.let(NoteState::valueOf),
        textStyle = if (readBoolean()) textStyle() else null,
    )

    private fun picture(): ByteArray {
        val size = readInt()
        if (size !in 1..Stamp.MAX_PICTURE_BYTES) throw IOException("A picture of $size bytes")
        return ByteArray(size).also(::readFully)
    }

    private fun stamp(): Stamp = when (val kind = readByte().toInt()) {
        STAMP_WORDS -> Stamp.Words(text(), text(), text(), readInt())
        STAMP_PICTURE -> Stamp.Picture(picture())
        STAMP_SIGNATURE -> Stamp.Signature(picture(), text(), text(), readInt())
        else -> throw IOException("Unknown stamp $kind")
    }

    private fun ids(): List<AnnotationId> = list { AnnotationId(readInt()) }

    private fun rect(): Rect = Rect(readFloat(), readFloat(), readFloat(), readFloat())

    private fun point(): Point = Point(readFloat(), readFloat())

    fun <T> list(read: () -> T): List<T> {
        val count = readInt()
        if (count !in 0..AnnotationContent.MAX_POINTS) throw IOException("A list of $count items")
        return List(count) { read() }
    }

    fun text(): String {
        val length = readInt()
        if (length !in 0..EditLogFormat.MAX_RECORD_BYTES) throw IOException("A text of $length bytes")
        return ByteArray(length).also(::readFully).decodeToString(throwOnInvalidSequence = true)
    }

    private fun nullableInt(): Int? = if (readBoolean()) readInt() else null

    fun nullableLong(): Long? = if (readBoolean()) readLong() else null
}

/** What an edit of every page, which says nothing besides, is written as. */
private fun kindOfEveryPage(edit: DocumentEdit): Int = when (edit) {
    DocumentEdit.ResetForm -> EDIT_RESET_FORM
    DocumentEdit.FlattenForm -> EDIT_FLATTEN_FORM
    else -> EDIT_FLATTEN_ALL
}

/** By name, as kinds may be added. */
private fun EditWriter.hiddenData(kinds: Set<HiddenData>) = list(kinds.toList()) { text(it.name) }

private fun EditReader.hiddenData(): Set<HiddenData> = list { HiddenData.valueOf(text()) }.toSet()

private fun EditWriter.textStyle(style: PageTextStyle) {
    text(style.font.key)
    writeBoolean(style.bold)
    writeBoolean(style.italic)
    text(style.alignment.name)
}

private fun EditReader.textStyle(): PageTextStyle {
    val key = text()
    val font = PageFont.of(key) ?: throw IOException("Unknown font $key")
    return PageTextStyle(font, readBoolean(), readBoolean(), TextAlignment.valueOf(text()))
}
