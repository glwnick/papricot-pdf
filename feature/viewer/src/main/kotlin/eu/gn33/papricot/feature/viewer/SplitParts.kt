// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.model.LinkTarget

/** Pages, from 0, that go into a file of their own, which the document calls [title] if it has a name for them. */
internal data class DocumentPart(val pages: List<Int>, val title: String? = null)

/** How a document is split into files (docs/adr/0069-extracting-and-splitting.md). */
internal sealed interface SplitWay {
    /** The parts of a document of [pageCount] pages; null if this way gives none. */
    fun partsOf(pageCount: Int): List<DocumentPart>?

    /** Every [size] pages, as the reader typed it; the last file has what is left. */
    data class Every(val size: String) : SplitWay {
        override fun partsOf(pageCount: Int): List<DocumentPart>? {
            val each = size.trim().toIntOrNull()?.takeIf { it in 1..pageCount } ?: return null
            return (0 until pageCount).chunked(each) { DocumentPart(it.toList()) }
        }
    }

    /** A file for each part of [ranges], as in "1-3, 5". */
    data class Ranges(val ranges: String) : SplitWay {
        override fun partsOf(pageCount: Int): List<DocumentPart>? = rangesIn(ranges, pageCount)?.map { DocumentPart(it) }
    }

    /**
     * A file for each entry at the top of the [outline], up to the page of the next one, and one for the pages before the
     * first. Where the only entry at the top is the title of it all, those right below it count. Entries that lead to the
     * same page share a file, with the name of the first.
     */
    data class Chapters(val outline: Outline) : SplitWay {
        override fun partsOf(pageCount: Int): List<DocumentPart>? {
            val top = outline.entries.filter { it.depth == 0 }
            val chapters = if (top.size == 1 && top.single().hasChildren) outline.entries.filter { it.depth == 1 } else top
            val starts = sortedMapOf<Int, String?>()
            for (entry in chapters) {
                val page = outline.firstPageOf(entry)?.takeIf { it in 0 until pageCount } ?: continue
                if (page !in starts) starts[page] = entry.title
            }
            if (starts.isEmpty()) return null
            if (0 !in starts) starts[0] = null
            val ends = starts.keys.drop(1) + pageCount
            return starts.entries.zip(ends) { (start, title), end -> DocumentPart((start until end).toList(), title) }
        }
    }
}

/** The page [entry] leads to, or the first one below it that leads to one. */
private fun Outline.firstPageOf(entry: OutlineEntry): Int? =
    entries.subList(entry.index, entry.end).firstNotNullOfOrNull { (it.target as? LinkTarget.Page)?.page?.value }

/**
 * A name for the file of each of [parts] of the document [document], which has [pageCount] pages: its own name, with the
 * part's title and a number that keeps them in order, or the numbers of its pages. No two are alike, even where case does
 * not count. They end in [extension].
 */
internal fun fileNamesOf(
    parts: List<DocumentPart>,
    document: String,
    pageCount: Int,
    extension: String = PDF_EXTENSION,
): List<String> {
    val base = document.removePdfExtension().asFileName(MAX_BASE)
    val taken = HashSet<String>()
    val numbered = parts.any { it.title != null }
    return parts.mapIndexed { index, part ->
        val pages = part.pages.asRange(pageCount)
        val own = part.title?.asFileName(MAX_TITLE)?.ifEmpty { null } ?: pages
        val name = if (numbered) "${(index + 1).padded(parts.size)} $own" else own
        val full = "$base - $name"
        (sequenceOf(full) + generateSequence(2) { it + 1 }.map { "$full ($it)" }).first { taken.add(it.lowercase()) } + extension
    }
}

/** What these pages are called: the first and last if they follow each other, or else the first and how many more there are. */
private fun List<Int>.asRange(pageCount: Int): String {
    val first = (first() + 1).padded(pageCount)
    val last = (last() + 1).padded(pageCount)
    return when {
        size == 1 -> first
        last() - first() == size - 1 -> "$first-$last"
        else -> "$first+${size - 1}"
    }
}

/** With as many digits as [most] has, so that files sorted by name are in order. */
private fun Int.padded(most: Int): String = toString().padStart(most.toString().length, '0')

private fun String.removePdfExtension(): String = if (endsWith(PDF_EXTENSION, ignoreCase = true)) dropLast(PDF_EXTENSION.length) else this

/** This as part of a file's name on any system, at most [length] characters long. */
private fun String.asFileName(length: Int): String {
    val clean = map { if (it in FORBIDDEN || it.isISOControl() || it in DIRECTIONS) ' ' else it }.joinToString("")
        .replace(SPACES, " ").trim(' ', '.')
    if (clean.length <= length) return clean
    // Never half of a character beyond the first 65,536.
    val end = if (clean[length - 1].isHighSurrogate()) length - 1 else length
    return clean.substring(0, end).trim(' ', '.')
}

private const val PDF_EXTENSION = ".pdf"

/** Letters may take three bytes, and a name 255 on most systems. */
private const val MAX_BASE = 40
private const val MAX_TITLE = 34
private const val FORBIDDEN = "/\\:*?\"<>|"

/** Marks that turn the direction of the text after them, which would have a name read as another. */
private const val DIRECTIONS = "\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069"
private val SPACES = Regex("\\s+")
