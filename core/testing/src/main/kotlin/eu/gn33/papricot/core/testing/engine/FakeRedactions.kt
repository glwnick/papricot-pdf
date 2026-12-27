// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.engine.api.RedactedWords
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect

/**
 * Takes out what lies under the marks on a fake document's [pages] as the real engine does (docs/adr/0080-redaction.md), but for
 * marks that are not upright, which count as the box around them. A picture under a mark goes whole.
 */
internal class FakeRedactions(val pages: FakePages, val metadata: DocumentMetadata) {
    /** The document with the marks applied; [hidden] goes as well. */
    class Made(val pages: FakePages, val metadata: DocumentMetadata, val hidden: Set<HiddenData>)

    private val settled = pages.pages.map { if (marksOn(it).isEmpty()) it else FakePageTexts.settled(it) }
    private val count = settled.sumOf { page -> page.annotations.count(::isMark) }
    private val words = RedactedWords(settled.flatMap(::textsUnderMarks))

    private fun textsUnderMarks(page: FakePage): List<String> =
        marksOn(page).flatMap { mark -> page.text.mapNotNull { textUnder(it, mark) } }

    fun pending(withTitles: Boolean): PendingRedactions = PendingRedactions(
        count,
        settled.count { page -> page.annotations.any(::isMark) },
        if (count == 0 || !withTitles) 0 else titlesIn(pages.outline) + details().count { it != null && words.leftOutOf(it) != null },
    )

    fun applied(edit: DocumentEdit.ApplyRedactions): Made? {
        if (count == 0) return null
        val marked = settled.flatMap { page -> page.widgets.filter { isUnder(it.bounds, page) && it.value.isNotEmpty() } }
        val emptied = marked.mapTo(HashSet()) { it.name }
        val left = settled.map { page -> page.redacted(emptied) }
        return Made(
            pages.copy(pages = left, outline = if (edit.titles) pages.outline.map(::cleaned) else pages.outline),
            if (edit.titles) metadata.cleaned() else metadata,
            edit.hidden,
        )
    }

    private fun FakePage.redacted(emptied: Set<String>): FakePage {
        val marks = marksOn(this)
        val gone = annotations.filterTo(mutableListOf()) { isMark(it) || isTouched(it, this) }
        do {
            val answers = annotations.filter { answer -> answer !in gone && gone.any { it.id == answer.content.inReplyTo } }
            gone += answers
        } while (answers.isNotEmpty())
        return copy(
            boxes = boxes.flatMap { box -> marks.fold(listOf(box)) { parts, mark -> parts.flatMap { it.without(mark) } } } +
                marks.map { FakeBox(it, BLACK) },
            text = text.flatMap { it.without(marks) },
            links = links.filterNot { isUnder(it.bounds, this) },
            annotations = annotations - gone.toSet(),
            widgets = widgets.filterNot { isUnder(it.bounds, this) }.map { if (it.name in emptied) it.copy(value = "") else it },
        )
    }

    private fun isTouched(annotation: Annotation, page: FakePage): Boolean {
        val points = annotation.content.ink.flatten()
        return if (points.isEmpty()) isUnder(annotation.content.bounds, page) else points.any { point -> marksOn(page).any { point in it } }
    }

    /** The pieces of this line between the marks. */
    private fun FakeTextRun.without(marks: List<Rect>): List<FakeTextRun> {
        val pieces = mutableListOf<IntRange>()
        for (index in text.indices) {
            if (marks.any { placeOf(index) in it }) continue
            val last = pieces.lastOrNull()
            if (last?.last == index - 1) {
                pieces[pieces.lastIndex] = last.first..index
            } else {
                pieces += index..index
            }
        }
        return if (pieces.singleOrNull() == text.indices) {
            listOf(this)
        } else {
            pieces.map {
                FakeTextRun(text.substring(it), boundsOf(it), rightToLeft)
            }
        }
    }

    private fun FakeTextRun.boundsOf(piece: IntRange): Rect {
        val width = bounds.width / text.length
        val left = if (rightToLeft) bounds.right - (piece.last + 1) * width else bounds.left + piece.first * width
        return Rect(left, bounds.top, left + (piece.last - piece.first + 1) * width, bounds.bottom)
    }

    /** The middle of the letter at [index]. */
    private fun FakeTextRun.placeOf(index: Int): Point =
        with(boundsOf(index..index)) { Point((left + right) / 2, (top + bottom) / 2) }

    private fun textUnder(run: FakeTextRun, mark: Rect): String? =
        run.text.filterIndexed { index, _ -> with(run) { placeOf(index) } in mark }.ifBlank { null }

    private fun details() = with(metadata) { listOf(title, author, subject, keywords) }

    private fun DocumentMetadata.cleaned(): DocumentMetadata {
        fun String?.cleaned() = this?.let { words.leftOutOf(it) ?: it }
        return copy(title = title.cleaned(), author = author.cleaned(), subject = subject.cleaned(), keywords = keywords.cleaned())
    }

    private fun titlesIn(items: List<OutlineItem>): Int =
        items.sumOf { titlesIn(it.children) + if (words.leftOutOf(it.title) != null) 1 else 0 }

    private fun cleaned(item: OutlineItem): OutlineItem =
        item.copy(title = words.leftOutOf(item.title) ?: item.title, children = item.children.map(::cleaned))

    companion object {
        /** The mark on [area] of [page]. */
        fun markOf(area: DocumentEdit.RedactionArea, page: FakePage): AnnotationContent {
            val quads = area.quads.ifEmpty { listOf(quadOf(Rect(0f, 0f, page.size.width, page.size.height))) }
            val bounds = quads.map { it.bounds }.reduce { all, one ->
                Rect(minOf(all.left, one.left), minOf(all.top, one.top), maxOf(all.right, one.right), maxOf(all.bottom, one.bottom))
            }
            return AnnotationContent(AnnotationKind.Redact, bounds, quads = quads)
        }

        private fun quadOf(area: Rect) =
            with(area) { Quad(Point(left, top), Point(right, top), Point(left, bottom), Point(right, bottom)) }

        private const val BLACK = 0xFF000000.toInt()

        private fun isMark(annotation: Annotation) = annotation.content.kind == AnnotationKind.Redact

        private fun marksOn(page: FakePage): List<Rect> = page.annotations.filter(::isMark)
            .flatMap { mark -> mark.content.quads.map { it.bounds }.ifEmpty { listOf(mark.content.bounds) } }

        private fun isUnder(bounds: Rect, page: FakePage) = marksOn(page).any { meet(it, bounds) }
    }
}

/** What is left of this box beside [mark]. */
private fun FakeBox.without(mark: Rect): List<FakeBox> = when {
    !meet(bounds, mark) -> listOf(this)
    isPicture -> emptyList()
    else -> with(bounds) {
        val top = maxOf(top, mark.top)
        val bottom = minOf(bottom, mark.bottom)
        listOf(
            Rect(left, this.top, right, top),
            Rect(left, bottom, right, this.bottom),
            Rect(left, top, maxOf(left, mark.left), bottom),
            Rect(minOf(right, mark.right), top, right, bottom),
        ).filterNot { it.isEmpty }.map { copy(bounds = it) }
    }
}

private fun meet(one: Rect, other: Rect) =
    one.left < other.right && other.left < one.right && one.top < other.bottom && other.top < one.bottom
