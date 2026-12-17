// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect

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
     * Makes [edit] as one step that [undo] takes back. An annotation id that is not on the edit's page, or a change of
     * an annotation's kind, throws [IllegalArgumentException]. Cancelling the call does not stop an edit once it has
     * begun: it is made, or not at all.
     */
    suspend fun edit(edit: DocumentEdit): EditResult

    /** Takes back the last edit not yet taken back; throws [IllegalStateException] if there is none. */
    suspend fun undo(): EditResult

    /** Makes again the last edit [undo] took back; throws [IllegalStateException] if there is none. */
    suspend fun redo(): EditResult

    /** Whether there is something to undo or redo, and whether the document has unsaved changes. */
    suspend fun editState(): EditState

    companion object {
        /** Most annotations one [annotations] call returns; a real page has far fewer. */
        const val MAX_ANNOTATIONS: Int = 10_000
    }
}

/**
 * One change to a document, made by [DocumentSession.edit] as one step that [DocumentSession.undo] takes back.
 * Every edit belongs to one [page].
 */
sealed interface DocumentEdit {
    val page: PageIndex

    /** Makes a new annotation on [page]. Its kind must be one of [AnnotationKinds.creatable]. */
    data class AddAnnotation(override val page: PageIndex, val content: AnnotationContent) : DocumentEdit {
        init {
            require(content.kind in AnnotationKinds.creatable) { "Annotations of kind ${content.kind} cannot be made" }
        }
    }

    /**
     * Gives the annotation [id] on [page] new [content]; its kind cannot change. Its points ([AnnotationContent.quads],
     * [AnnotationContent.ink], and so on) are replaced too, so moving an annotation means giving it moved points.
     */
    data class ChangeAnnotation(override val page: PageIndex, val id: AnnotationId, val content: AnnotationContent) : DocumentEdit

    /** Deletes the annotations [ids] from [page], with the replies to them (docs/adr/0043-notes.md). */
    data class DeleteAnnotations(override val page: PageIndex, val ids: List<AnnotationId>) : DocumentEdit {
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
    data class MoveAnnotations(override val page: PageIndex, val ids: List<AnnotationId>, val placement: Placement) : DocumentEdit {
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
    ) : DocumentEdit {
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
    data class EraseInk(override val page: PageIndex, val path: List<Point>, val radius: Float) : DocumentEdit {
        init {
            require(path.size in 1..MAX_ERASER_POINTS) { "An eraser path has 1 to $MAX_ERASER_POINTS points: ${path.size}" }
            require(radius > 0f && radius <= MAX_ERASER_RADIUS) { "An eraser reaches up to $MAX_ERASER_RADIUS points: $radius" }
            require(path.all { it.x.isFinite() && it.y.isFinite() }) { "An eraser path is finite" }
        }
    }

    companion object {
        /** The most annotations one edit takes. */
        const val MAX_IDS: Int = 1_000

        /** The most points of one eraser's path. */
        const val MAX_ERASER_POINTS: Int = 10_000

        /** The widest an eraser reaches to either side, in points. */
        const val MAX_ERASER_RADIUS: Float = 200f

        private const val RGB_MAX = 0xFFFFFF

        private fun Rect.isFiniteBox(): Boolean =
            listOf(left, top, right, bottom).all { it.isFinite() } && width >= 0f && height >= 0f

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
    )
}

/**
 * Where an edit, undo or redo changed how [page] looks: [areas] in page coordinates, which must be rendered again.
 * The rest of the page is unchanged.
 */
data class PageChange(val page: PageIndex, val areas: List<Rect>)

/**
 * Whether there is a step to undo or redo, and whether the document differs from the file it was opened from.
 * An undo back to how the file was can still leave [hasUnsavedChanges] true: the engine does not compare contents.
 * [savesInFull] is whether a save now writes the document anew rather than appending to its file, which breaks
 * signatures: as [eu.gn33.papricot.core.model.DocumentInfo.savedInFull] says when it opens, or later, if the engine
 * found damage and repaired the document while reading it.
 */
data class EditState(
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val hasUnsavedChanges: Boolean = false,
    val savesInFull: Boolean = false,
) {
    companion object {
        /** The state of a document no one has changed. */
        val Unchanged: EditState = EditState()
    }
}

/**
 * The outcome of [DocumentSession.edit], [DocumentSession.undo] or [DocumentSession.redo]: what changed on screen
 * ([changes]), the [state] afterwards, and for an added annotation the id it got ([added]). An edit that changed
 * nothing has no [changes].
 */
data class EditResult(val changes: List<PageChange>, val state: EditState, val added: AnnotationId? = null)
