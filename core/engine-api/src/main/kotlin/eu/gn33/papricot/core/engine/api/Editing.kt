// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import java.io.IOException

/**
 * How a [DocumentSession] reads the annotations of a document and changes it (ADR 0035), with the errors and threading
 * of [DocumentSession]. Documents other than PDF have no annotations, and editing them throws [IllegalStateException].
 */
interface DocumentEditing {
    /**
     * The annotations on [page] that a reader sees, in the order the file lists them (later ones are drawn on top); the
     * first [MAX_ANNOTATIONS] if there are more. Links, form fields and pop-up windows are not among them.
     */
    suspend fun annotations(page: PageIndex): List<Annotation>

    /**
     * Makes [edit] as one step that [undo] takes back. A page outside the document, an annotation id that is not on the
     * edit's page, or a change of an annotation's kind, throws [IllegalArgumentException]. Cancelling the call does not
     * stop an edit once it has begun: it is made, or not at all. [scripts] says whether the scripts of a form run while a
     * [DocumentEdit.FieldEdit] fills a field of it; other edits run none.
     */
    suspend fun edit(edit: DocumentEdit, scripts: FormScripts = FormScripts.Off): EditResult

    /** Takes back the last edit not yet taken back; throws [IllegalStateException] if there is none. */
    suspend fun undo(): EditResult

    /** Makes again the last edit [undo] took back; throws [IllegalStateException] if there is none. */
    suspend fun redo(): EditResult

    /** Whether there is something to undo or redo, and whether the document has unsaved changes. */
    suspend fun editState(): EditState

    /**
     * Has this document know the font the reader added as [id], which [file] holds, so that text can be written on its pages
     * in it (docs/adr/0079-text-on-pages.md); text in a font it does not know is written in one of the app's. The file is read
     * now, and not kept. Throws [IOException] if it cannot be.
     */
    suspend fun addFont(id: String, file: DocumentSource)

    companion object {
        /** Most annotations one [annotations] call returns; a real page has far fewer. */
        const val MAX_ANNOTATIONS: Int = 10_000
    }
}

/**
 * One change to a document, made by [DocumentSession.edit] as one step that [DocumentSession.undo] takes back: most
 * belong to one page ([PageEdit]), a few to the whole document.
 */
sealed interface DocumentEdit {
    /** An edit of one [page]. */
    sealed interface PageEdit : DocumentEdit {
        val page: PageIndex
    }

    /** Makes a new annotation on [page]. Its kind must be one of [AnnotationKinds.creatable]. */
    data class AddAnnotation(override val page: PageIndex, val content: AnnotationContent) : PageEdit {
        init {
            require(content.kind in AnnotationKinds.creatable) { "Annotations of kind ${content.kind} cannot be made" }
        }
    }

    /**
     * Makes a stamp on [page] that looks as [stamp] says, by [author] (empty for none), as large as fits in [bounds]
     * keeping its proportions, centered in them (docs/adr/0046-outline-stamps-flattening.md).
     */
    data class AddStamp(override val page: PageIndex, val bounds: Rect, val stamp: Stamp, val author: String = "") : PageEdit {
        init {
            require(bounds.isFiniteBox() && bounds.width > 0f && bounds.height > 0f) { "A stamp goes in a finite box: $bounds" }
            require(author.length <= AnnotationContent.MAX_TEXT) { "An author of at most ${AnnotationContent.MAX_TEXT} characters" }
        }
    }

    /**
     * Gives the annotation [id] on [page] new [content]; its kind cannot change. Its points ([AnnotationContent.quads],
     * [AnnotationContent.ink], and so on) are replaced too, so moving an annotation means giving it moved points.
     */
    data class ChangeAnnotation(override val page: PageIndex, val id: AnnotationId, val content: AnnotationContent) : PageEdit

    /** Deletes the annotations [ids] from [page], with the replies to them (docs/adr/0043-notes.md). */
    data class DeleteAnnotations(override val page: PageIndex, val ids: List<AnnotationId>) : PageEdit {
        init {
            requireIds(ids)
        }
    }

    /**
     * Moves the annotations [ids] on [page], and resizes them, by [placement] (docs/adr/0044-selecting-and-erasing.md):
     * as [eu.gn33.papricot.core.model.placed] says, keeping how each looks. Each must be of a kind that
     * [eu.gn33.papricot.core.model.canMove], and if the placement resizes, that
     * [eu.gn33.papricot.core.model.canResize], or [IllegalArgumentException]. The placement's boxes are finite and not
     * turned inside out, and one with width or height keeps it: a box squashed to a line cannot be stretched back.
     */
    data class MoveAnnotations(override val page: PageIndex, val ids: List<AnnotationId>, val placement: Placement) : PageEdit {
        init {
            requireIds(ids)
            val (from, to) = placement
            require(from.isFiniteBox() && to.isFiniteBox()) { "A placement goes from and to finite boxes: $placement" }
            require((from.width == 0f || to.width > 0f) && (from.height == 0f || to.height > 0f)) {
                "A placement keeps a box's width and height: $placement"
            }
        }
    }

    /**
     * Gives the annotations [ids] on [page] [color] (`0xRRGGBB`, a text box's text) and [opacity], where given, keeping
     * how each is drawn otherwise: ink keeps its outline.
     */
    data class RestyleAnnotations(
        override val page: PageIndex,
        val ids: List<AnnotationId>,
        val color: Int? = null,
        val opacity: Float? = null,
    ) : PageEdit {
        init {
            requireIds(ids)
            require(color == null || color in 0..RGB_MAX) { "A color is 0xRRGGBB: $color" }
            require(opacity == null || opacity in 0f..1f) { "Opacity is from 0 to 1: $opacity" }
            require(color != null || opacity != null) { "A restyle changes something" }
        }
    }

    /**
     * Erases the ink on [page] along [path], as far as [radius] points to either side of what it draws
     * ([eu.gn33.papricot.core.model.InkErasing.reachOf]): each ink annotation loses what the eraser reached, keeping how
     * the rest of it looks, and one left with nothing is deleted. Ink the eraser did not reach stays as it is; reaching
     * none, the edit changes nothing and is no step to undo (an [EditResult] without changes).
     */
    data class EraseInk(override val page: PageIndex, val path: List<Point>, val radius: Float) : PageEdit {
        init {
            require(path.size in 1..MAX_ERASER_POINTS) { "An eraser path has 1 to $MAX_ERASER_POINTS points: ${path.size}" }
            require(radius > 0f && radius <= MAX_ERASER_RADIUS) { "An eraser reaches up to $MAX_ERASER_RADIUS points: $radius" }
            require(path.all { it.x.isFinite() && it.y.isFinite() }) { "An eraser path is finite" }
        }
    }

    /**
     * Flattens the annotations [ids] on [page] into its content (docs/adr/0046-outline-stamps-flattening.md): each is drawn
     * as it is now, as part of the page, and is no longer an annotation; notes with their replies and pop-up windows.
     * Hidden ones and those drawn only when printing are kept as they are, and so are marks for redaction, which wait to be
     * applied ([ApplyRedactions]). One that is drawn as nothing is only deleted.
     */
    data class FlattenAnnotations(override val page: PageIndex, val ids: List<AnnotationId>) : PageEdit {
        init {
            requireIds(ids)
        }
    }

    /**
     * Fills the field of [widget] on [page] with [value] (docs/adr/0049-forms-in-the-engine.md): a text field or combo box
     * that [eu.gn33.papricot.core.model.FormWidget.isFillable], or [IllegalArgumentException]; a combo box takes one of its
     * choices' values, and an editable one also any text. A list box is chosen in with [ChooseOptions]. Every widget of the field
     * shows the new value. The value the field already has, or one the field's own checks refuse, changes nothing and is
     * no step to undo (an [EditResult] without changes, whose [ScriptOutcome.refused] tells the two apart). Any field can
     * be cleared, whatever its checks say. [isPassword] says the field hides what is typed: such a value is never written
     * anywhere outside the document, nor in [toString].
     */
    data class FillField(
        override val page: PageIndex,
        override val widget: WidgetId,
        val value: String,
        val isPassword: Boolean = false,
    ) : FieldEdit {
        init {
            require(value.length <= FormWidget.MAX_TEXT) { "A value of at most ${FormWidget.MAX_TEXT} characters" }
        }

        override fun toString(): String = "FillField(page=$page, widget=$widget, value=${if (isPassword) "(hidden)" else value})"
    }

    /**
     * Chooses [values] in the list box [widget] on [page], and no other (docs/adr/0049-forms-in-the-engine.md): values of
     * its options, each once, at most one unless it takes several, or [IllegalArgumentException]; none clears it. The
     * values it has chosen already change nothing and are no step to undo.
     */
    data class ChooseOptions(override val page: PageIndex, override val widget: WidgetId, val values: List<String>) : FieldEdit {
        init {
            require(values.size <= FormWidget.MAX_OPTIONS) { "At most ${FormWidget.MAX_OPTIONS} values" }
            require(values.sumOf { it.length } <= FormWidget.MAX_TEXT) { "Values of at most ${FormWidget.MAX_TEXT} characters" }
            require(values.toSet().size == values.size) { "Each value once" }
        }
    }

    /**
     * Turns the checkbox or radio button [widget] on [page] on, or off where its field allows that: a checkbox always, a
     * radio button only in a group that may have none on. Other buttons of a radio group turn off. A widget of another
     * kind, or one not [eu.gn33.papricot.core.model.FormWidget.isFillable], throws [IllegalArgumentException].
     */
    data class ToggleField(override val page: PageIndex, override val widget: WidgetId) : FieldEdit

    /** An edit of the form field shown by [widget] on [page] (docs/adr/0049-forms-in-the-engine.md). */
    sealed interface FieldEdit : PageEdit {
        val widget: WidgetId
    }

    /**
     * Flattens every annotation of the document, as [FlattenAnnotations] flattens some; form fields and links stay.
     * A document without any changes nothing, and is no step to undo.
     */
    data object FlattenAllAnnotations : DocumentEdit

    /**
     * Gives every field of the form the value the form came with, its default, or none if it has no default
     * (docs/adr/0054-reset-flatten-xfa.md): fields a reader cannot fill in and hidden ones too, but not push buttons and
     * signatures. Nothing is calculated again. A form whose fields all have it already is not changed, and it is no step
     * to undo.
     */
    data object ResetForm : DocumentEdit

    /**
     * Flattens the form into the pages (docs/adr/0054-reset-flatten-xfa.md): each field is drawn as it is now, as part of
     * its page, and is no longer a field; hidden ones only go. Signature fields stay, signed or not, and so do fields seen
     * only when printing. A document without fields to flatten is not changed, and it is no step to undo.
     */
    data object FlattenForm : DocumentEdit

    /**
     * Gives the document [title], [author], [subject] and [keywords], each empty for none, in its information dictionary and
     * its XMP metadata alike (docs/adr/0073-tools-and-document-details.md). Those it has already, as [DocumentSession.metadata]
     * gives them, are left as the file has them; if that is all of them, nothing changes and it is no step to undo.
     */
    data class SetDetails(val title: String, val author: String, val subject: String, val keywords: String) : DocumentEdit {
        init {
            val longest = maxOf(title.length, author.length, subject.length, keywords.length)
            require(longest <= DocumentMetadata.MAX_TEXT) { "Details of at most ${DocumentMetadata.MAX_TEXT} characters: $longest" }
        }
    }

    /**
     * Takes what [DocumentSession.hiddenData] finds of [kinds] out of the document (docs/adr/0075-removing-hidden-data.md): the
     * pages look as they did, but for comments, if they go. The next save writes the document in full, without its earlier versions
     * and all that nothing in it needs any more, whatever the [kinds]. If it has nothing of them, nothing changes and it is
     * no step to undo.
     */
    data class RemoveHiddenData(val kinds: Set<HiddenData>) : DocumentEdit {
        init {
            require(kinds.isNotEmpty()) { "Nothing to remove" }
        }
    }

    /**
     * Takes what lies under the document's marks for redaction ([eu.gn33.papricot.core.model.AnnotationKind.Redact]) out of it
     * (docs/adr/0080-redaction.md), with the marks, whose areas are filled with their inner color, or black: text letter by letter,
     * parts of pictures and shapes, and whole annotations, links and form fields, whose value is then shown nowhere. What lies
     * beside a mark stays as it is. With [titles], text that was marked is also left out of the titles in the outline and of
     * the document's details, and [hidden] goes as [RemoveHiddenData] takes it out. The next save writes the document in full,
     * without its earlier versions. Without any marks nothing changes and it is no step to undo.
     */
    data class ApplyRedactions(val titles: Boolean = false, val hidden: Set<HiddenData> = emptySet()) : DocumentEdit

    /**
     * Marks every one of [areas] for redaction, each with a mark of its own, as adding an annotation of kind
     * [eu.gn33.papricot.core.model.AnnotationKind.Redact] does, but all as one step to undo. Nothing is taken out before
     * [ApplyRedactions].
     */
    data class MarkForRedaction(val areas: List<RedactionArea>) : DocumentEdit {
        init {
            require(areas.isNotEmpty()) { "Nothing to mark" }
            val parts = areas.sumOf { it.parts }
            require(parts <= MAX_MARKED_PARTS) { "An edit marks at most $MAX_MARKED_PARTS parts: $parts" }
            require(areas.all { area -> area.quads.all { it.isFinite() } }) { "What is marked is finite" }
        }
    }

    /** What one mark covers of [page]: [quads], such as the lines of a passage, or the whole page if there are none. */
    data class RedactionArea(val page: PageIndex, val quads: List<Quad> = emptyList()) {
        /** How much it counts towards [MAX_MARKED_PARTS]. */
        val parts: Int get() = quads.size.coerceAtLeast(1)
    }

    /**
     * Adds [entries] to the document's outline (its table of contents), in their order, under a top-level entry titled
     * [heading] at its end: the last one of that title already there, or a new one, which goes to the first entry's page.
     * An entry already under it, of the same title and page, is not added again; with none to add, nothing changes and
     * it is no step to undo. Titles are trimmed and not empty.
     */
    data class AddOutlineEntries(val heading: String, val entries: List<OutlineEntry>) : DocumentEdit {
        init {
            require(entries.size in 1..MAX_OUTLINE_ENTRIES) { "An edit adds 1 to $MAX_OUTLINE_ENTRIES entries: ${entries.size}" }
            require((entries.map { it.title } + heading).all { it.isNotBlank() && it.trim() == it && it.length <= MAX_TITLE }) {
                "Titles are trimmed, not empty and at most $MAX_TITLE characters"
            }
        }
    }

    /**
     * An edit of the pages themselves (docs/adr/0064-page-changes.md), of [pages], each named once. What belongs to a page goes
     * with it: its annotations, form fields, links to it, the outline's entries for it and its part of the structure. Page
     * labels stay with their place in the document. [EditResult.pages] says where every page is afterwards; an edit that
     * leaves all as they are is no step to undo.
     */
    sealed interface PagesEdit : DocumentEdit {
        val pages: List<PageIndex>
    }

    /** Moves [pages], in the order they have, before the page now at [before], or to the end if that is how many there are. */
    data class MovePages(override val pages: List<PageIndex>, val before: Int) : PagesEdit {
        init {
            requirePages(pages)
            require(before >= 0) { "A place in the document: $before" }
        }
    }

    /** Turns [pages] by [quarterTurns] to the right, 1 to 3. */
    data class RotatePages(override val pages: List<PageIndex>, val quarterTurns: Int) : PagesEdit {
        init {
            requirePages(pages)
            require(quarterTurns in 1..MAX_QUARTER_TURNS) { "A page turns by one to three quarters: $quarterTurns" }
        }
    }

    /**
     * Deletes [pages], but not all there are. What leads to them goes too: links, entries of the outline with nothing below
     * them, form fields shown nowhere else. Unless the document is signed, the next save writes it anew without them.
     */
    data class DeletePages(override val pages: List<PageIndex>) : PagesEdit {
        init {
            requirePages(pages)
        }
    }

    /**
     * Puts copies of [pages], in the order they have, after the last of them. Their annotations are copied; form fields get
     * names of their own, so filling in the copy leaves the original as it is, and copied signature fields are not signed.
     */
    data class DuplicatePages(override val pages: List<PageIndex>) : PagesEdit {
        init {
            requirePages(pages)
        }
    }

    /** Puts an empty page of [size] before the page now at [before], or at the end if that is how many there are. */
    data class InsertBlankPage(val before: Int, val size: PageSize) : PagesEdit {
        override val pages: List<PageIndex> get() = emptyList()

        init {
            require(before >= 0) { "A place in the document: $before" }
            require(size.width in MIN_PAGE_SIDE..MAX_PAGE_SIDE && size.height in MIN_PAGE_SIDE..MAX_PAGE_SIDE) {
                "A page's sides are $MIN_PAGE_SIDE to $MAX_PAGE_SIDE points: $size"
            }
        }
    }

    /**
     * Puts the [count] pages of the PDF [file], which needs no password, such as one [DocumentSession.extractPages] wrote,
     * before the page now at [before], or at the end if that is how many there are (docs/adr/0067-copying-pages-between-documents.md).
     * Their annotations, form fields and outline entries come along; a field whose name is taken gets another. [file] is only
     * read while the edit is made, and stays the caller's; one that cannot be read, needs a password or has another number of
     * pages throws [DocumentDamagedException].
     */
    data class InsertPages(val file: DocumentSource, val count: Int, val before: Int) : PagesEdit {
        override val pages: List<PageIndex> get() = emptyList()

        init {
            require(before >= 0) { "A place in the document: $before" }
            require(count in 1..MAX_PAGES) { "An edit takes 1 to $MAX_PAGES pages: $count" }
        }
    }

    /** An entry of the outline to add: its [title] and the [page] it goes to. */
    data class OutlineEntry(val title: String, val page: PageIndex)

    companion object {
        /** The most entries one [AddOutlineEntries] adds: they cross between processes in one call. */
        const val MAX_OUTLINE_ENTRIES: Int = 1_000

        /** The longest title of an outline entry, as long as a bookmark's name (docs/adr/0026-bookmarks.md). */
        const val MAX_TITLE: Int = 200

        /** The most annotations one edit takes. */
        const val MAX_IDS: Int = 1_000

        /** The most parts of areas one [MarkForRedaction] marks: they cross between processes in one call. */
        const val MAX_MARKED_PARTS: Int = 10_000

        /** The most points of one eraser's path. */
        const val MAX_ERASER_POINTS: Int = 10_000

        /** The widest an eraser reaches to either side, in points. */
        const val MAX_ERASER_RADIUS: Float = 200f

        /** The shortest and longest side of a page to insert, in points: what every reader shows (PDF 2.0, annex C). */
        const val MIN_PAGE_SIDE: Float = 3f
        const val MAX_PAGE_SIDE: Float = 14_400f

        /** Three quarters to the right are one to the left; four are none. */
        const val MAX_QUARTER_TURNS: Int = 3

        /** The most pages of a document whose pages can be changed, before and after. */
        const val MAX_PAGES: Int = 100_000

        private const val RGB_MAX = 0xFFFFFF

        private fun Rect.isFiniteBox(): Boolean =
            listOf(left, top, right, bottom).all { it.isFinite() } && width >= 0f && height >= 0f

        private fun Quad.isFinite(): Boolean =
            listOf(upperLeft, upperRight, lowerLeft, lowerRight).all { it.x.isFinite() && it.y.isFinite() }

        private fun requirePages(pages: List<PageIndex>) {
            require(pages.size in 1..MAX_PAGES) { "An edit takes 1 to $MAX_PAGES pages: ${pages.size}" }
            require(pages.toSet().size == pages.size) { "A page is named twice" }
        }

        private fun requireIds(ids: List<AnnotationId>) {
            require(ids.size in 1..MAX_IDS) { "An edit takes 1 to $MAX_IDS annotations: ${ids.size}" }
            require(ids.toSet().size == ids.size) { "An annotation is named twice: $ids" }
        }
    }
}

/** The kinds of annotation the engine can make. */
object AnnotationKinds {
    val creatable: Set<AnnotationKind> = setOf(
        AnnotationKind.Text,
        AnnotationKind.FreeText,
        AnnotationKind.Line,
        AnnotationKind.Square,
        AnnotationKind.Circle,
        AnnotationKind.Polygon,
        AnnotationKind.PolyLine,
        AnnotationKind.Highlight,
        AnnotationKind.Underline,
        AnnotationKind.Squiggly,
        AnnotationKind.StrikeOut,
        AnnotationKind.Ink,
        AnnotationKind.PageText,
        AnnotationKind.Redact,
    )
}

/**
 * Where an edit, undo or redo changed how [page] looks: [areas] in page coordinates, which must be rendered again.
 * The rest of the page is unchanged: at any zoom, every pixel that changed lies within [SMOOTHED_EDGE_PIXELS] of an area,
 * so rendering only the areas, that much wider, is enough (docs/adr/0048-editing-performance.md).
 */
data class PageChange(val page: PageIndex, val areas: List<Rect>) {
    companion object {
        /** How far past the edge of what is drawn smoothing it reaches, in pixels. */
        const val SMOOTHED_EDGE_PIXELS: Int = 2
    }
}

/**
 * Whether there is a step to undo or redo, and whether the document differs from the file it was opened from.
 * An undo back to how the file was can still leave [hasUnsavedChanges] true: the engine does not compare contents.
 * [savesInFull] is whether a save now writes the document anew rather than appending to its file, which breaks
 * signatures: as [eu.gn33.papricot.core.model.DocumentInfo.savedInFull] says when it opens, or later, if the engine
 * found damage and repaired the document while reading it. [formFlattened] is whether the form was flattened
 * ([DocumentEdit.FlattenForm]) since the document opened and is so now, so it has no more fields to fill in.
 */
data class EditState(
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val hasUnsavedChanges: Boolean = false,
    val savesInFull: Boolean = false,
    val formFlattened: Boolean = false,
) {
    companion object {
        /** The state of a document no one has changed. */
        val Unchanged: EditState = EditState()
    }
}

/**
 * The outcome of [DocumentSession.edit], [DocumentSession.undo] or [DocumentSession.redo]: what changed on screen
 * ([changes]), whether the outline changed ([outlineChanged]), the [state] afterwards, and for an added annotation the id
 * it got ([added]). An edit that changed nothing has no [changes] and did not change the outline: it is no step.
 * [scripts] is what the form's scripts said and decided, if they ran. [pages] is what became of the pages, if any was moved,
 * turned, added or deleted; [changes] then count them as they are now. [detailsChanged] says whether [DocumentSession.metadata] did,
 * and [hiddenDataRemoved] whether [DocumentSession.hiddenData] did, with the links of pages.
 */
data class EditResult(
    val changes: List<PageChange>,
    val state: EditState,
    val added: AnnotationId? = null,
    val outlineChanged: Boolean = false,
    val scripts: ScriptOutcome = ScriptOutcome.Nothing,
    val pages: PagesChange? = null,
    val detailsChanged: Boolean = false,
    val hiddenDataRemoved: Boolean = false,
) {
    /** Whether the edit, undo or redo changed anything. */
    val changedAnything: Boolean
        get() = changes.isNotEmpty() || outlineChanged || pages != null || detailsChanged || hiddenDataRemoved
}
