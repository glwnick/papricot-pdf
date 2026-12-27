// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.InkErasing
import eu.gn33.papricot.core.model.canMove
import eu.gn33.papricot.core.model.canResize
import eu.gn33.papricot.core.model.canRestyle
import eu.gn33.papricot.core.model.placed

/**
 * How the fake engine deletes, moves, restyles and erases annotations already on a page, as the real one does
 * (docs/adr/0044-selecting-and-erasing.md): what each annotation of the page becomes, null for deleted, for those the
 * edit changes. Notes take their threads along; ink left with nothing is deleted.
 */
internal object FakeAnnotationChanges {
    /** The changes [edit] makes to [page]'s annotations; an id that is not among them throws [IllegalArgumentException]. */
    fun of(edit: DocumentEdit.PageEdit, page: List<Annotation>): Map<AnnotationId, AnnotationContent?> {
        val byId = page.associateBy { it.id }
        fun named(ids: List<AnnotationId>) = ids.map { id -> requireNotNull(byId[id]) { "No annotation $id on page ${edit.page.number}" } }
        return when (edit) {
            is DocumentEdit.DeleteAnnotations -> threadsOf(page, named(edit.ids).map { it.id }).associateWith { null }
            is DocumentEdit.FlattenAnnotations -> {
                val flattened = named(edit.ids).filter { it.content.kind != AnnotationKind.Redact }
                threadsOf(page, flattened.map { it.id }).associateWith { null }
            }
            is DocumentEdit.MoveAnnotations -> {
                for (annotation in named(edit.ids)) {
                    val kind = annotation.content.kind
                    require(kind.canMove) { "Annotations of kind $kind cannot be moved" }
                    require(!edit.placement.resizes || kind.canResize) { "Annotations of kind $kind cannot be resized" }
                }
                withReplies(page, named(edit.ids)).associate { it.id to it.content.placed(edit.placement) }
            }
            is DocumentEdit.RestyleAnnotations -> {
                for (annotation in named(edit.ids)) {
                    val kind = annotation.content.kind
                    require(kind.canRestyle) { "Annotations of kind $kind cannot be restyled" }
                }
                withReplies(page, named(edit.ids)).associate {
                    it.id to it.content.copy(color = edit.color ?: it.content.color, opacity = edit.opacity ?: it.content.opacity)
                }
            }
            is DocumentEdit.EraseInk -> erased(page, edit)
            is DocumentEdit.AddAnnotation, is DocumentEdit.ChangeAnnotation, is DocumentEdit.AddStamp,
            is DocumentEdit.FieldEdit,
            -> error(
                "Not a change of annotations on the page: $edit"
            )
        }
    }

    private fun erased(page: List<Annotation>, edit: DocumentEdit.EraseInk): Map<AnnotationId, AnnotationContent?> {
        val changes = mutableMapOf<AnnotationId, AnnotationContent?>()
        val emptied = mutableListOf<AnnotationId>()
        for (annotation in page.filter { it.content.kind == AnnotationKind.Ink }) {
            val ink = annotation.content.ink
            val reach = InkErasing.reachOf(edit.radius, annotation.content.borderWidth)
            if (!InkErasing.touches(ink, edit.path, reach)) continue
            val pieces = InkErasing.erased(ink, edit.path, reach)
            if (pieces.isEmpty()) emptied += annotation.id else changes[annotation.id] = annotation.content.copy(ink = pieces)
        }
        for (id in threadsOf(page, emptied)) changes[id] = null
        return changes
    }

    /** [ids] with the replies to them, and to those, as the real engine deletes a thread. */
    private fun threadsOf(page: List<Annotation>, ids: List<AnnotationId>): Set<AnnotationId> {
        val thread = ids.toMutableSet()
        do {
            val grew = thread.addAll(page.filter { it.content.inReplyTo in thread }.map { it.id })
        } while (grew)
        return thread
    }

    /** [annotations], each note followed by its thread, which is drawn where the note is. */
    private fun withReplies(page: List<Annotation>, annotations: List<Annotation>): List<Annotation> {
        val ids = linkedSetOf<AnnotationId>()
        for (annotation in annotations) {
            ids += annotation.id
            if (annotation.content.kind == AnnotationKind.Text) ids += threadsOf(page, listOf(annotation.id))
        }
        return ids.map { id -> page.first { it.id == id } }
    }
}
