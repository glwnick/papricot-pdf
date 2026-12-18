// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.PageTextSource
import eu.gn33.papricot.feature.viewer.canvas.SelectedText
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The marks text can have (docs/adr/0039-text-markup.md), each made by its [tool], in whose style it is drawn, as an
 * annotation of [kind]; [label] names it in menus.
 */
internal enum class TextMark(val tool: AnnotatingTool, val kind: AnnotationKind, @StringRes val label: Int) {
    Highlight(AnnotatingTool.TextHighlight, AnnotationKind.Highlight, R.string.viewer_mark_highlight),
    Underline(AnnotatingTool.Underline, AnnotationKind.Underline, R.string.viewer_mark_underline),
    StrikeOut(AnnotatingTool.StrikeOut, AnnotationKind.StrikeOut, R.string.viewer_mark_strikeout),
    Squiggly(AnnotatingTool.Squiggly, AnnotationKind.Squiggly, R.string.viewer_mark_squiggly),
    ;

    companion object {
        /** The mark [tool] makes; a highlight for a tool that does not mark text. */
        fun of(tool: AnnotatingTool): TextMark = entries.firstOrNull { it.tool == tool } ?: Highlight
    }
}

/**
 * The annotation that marks [quads] as [kind] in [style] (its width unused: MuPDF draws marks as wide as the text is
 * high) under [author]. Quads beyond what one annotation holds are left out; a page has far fewer lines.
 */
internal fun markContent(kind: AnnotationKind, quads: List<Quad>, style: ToolStyle, author: String): AnnotationContent {
    val kept = quads.take(MAX_QUADS)
    val bounds = kept.map { it.bounds }.reduce { all, one ->
        Rect(minOf(all.left, one.left), minOf(all.top, one.top), maxOf(all.right, one.right), maxOf(all.bottom, one.bottom))
    }
    return AnnotationContent(kind = kind, bounds = bounds, color = style.color, opacity = style.opacity, author = author, quads = kept)
}

/** The areas of [selected] on each of its pages that has text there, in the order of the pages. */
internal suspend fun selectedAreas(texts: PageTextSource, selected: SelectedText): List<Pair<Int, List<Quad>>> =
    selected.pages.mapNotNull { page ->
        val text = texts.textOf(page) ?: return@mapNotNull null
        val offsets = selected.on(page, text.text.length)
        val quads = if (offsets.isEmpty()) emptyList() else text.areas(offsets.first, offsets.last + 1)
        if (quads.isEmpty()) null else page to quads
    }

private const val MAX_QUADS = AnnotationContent.MAX_POINTS / 4

/**
 * Marks selected text of [document] (docs/adr/0039-text-markup.md) in the styles and under the author name [annotating]
 * gives: one annotation on each page of the selection, each its own step to undo.
 */
@Stable
internal class TextMarker(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val annotating: () -> Annotating,
) {
    /** Whether [selected] can be marked: in a PDF, on few enough pages to be one choice. */
    fun canMark(selected: SelectedText): Boolean =
        document.properties.info.version != null && selected.pages.count() <= MAX_MARKED_PAGES

    /** Marks [selected] with [mark], once editing is allowed; [then] runs once the pages show it, or it is gone with the document. */
    fun mark(selected: SelectedText, mark: TextMark, then: () -> Unit) {
        if (!canMark(selected)) return
        document.changes.consent.startEditing {
            scope.launch {
                try {
                    val settings = annotating()
                    for ((page, quads) in selectedAreas(document.contents.texts, selected)) {
                        val content = markContent(mark.kind, quads, settings.styleOf(mark.tool), settings.author)
                        document.file.edit(DocumentEdit.AddAnnotation(PageIndex(page), content))
                    }
                    document.renderer.awaitView()
                } catch (expected: EngineException) {
                    // The viewer says so: the engine stopped, or the page is damaged.
                } catch (expected: IllegalArgumentException) {
                    // The engine refused a mark: those before it are made.
                } finally {
                    then()
                }
            }
        }
    }

    companion object {
        /** The most pages one choice marks: a passage, not a document. */
        const val MAX_MARKED_PAGES: Int = 20
    }
}

/** A marker for [document] with the annotating settings as they are [now]. */
@Composable
internal fun rememberTextMarker(document: ShownDocument, now: Annotating): TextMarker {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(now)
    return remember(document, scope) { TextMarker(document, scope) { current } }
}
