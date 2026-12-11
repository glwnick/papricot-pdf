// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.LinkDestination
import com.artifex.mupdf.fitz.OutlineIterator
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import com.artifex.mupdf.fitz.Link as FitzLink

/** Finds where the links and outline entries of [document] lead (ADR 0021). Used under the document lock. */
internal class LinkTargets(private val document: Document, private val pageCount: Int) {
    /** Where [uri], as MuPDF writes link destinations, leads; null if nowhere the reader could go. */
    fun of(uri: String?): LinkTarget? = when {
        // An address longer than any real one could not be checked by the reader before it opens.
        uri.isNullOrEmpty() || uri.length > MAX_ADDRESS_LENGTH -> null
        FitzLink.isExternal(uri) -> LinkTarget.External(withScheme(uri))
        else -> placeOf(uri)
    }

    /** MuPDF makes a file of an address without a scheme; one that starts like a website's is meant as one. */
    private fun withScheme(uri: String): String =
        if (uri.startsWith(WEBSITE_AS_FILE, ignoreCase = true)) "https://" + uri.removeRange(0, FILE.length) else uri

    private fun placeOf(uri: String): LinkTarget.Page? {
        val destination = try {
            document.resolveLinkDestination(uri)
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            // One broken destination must not take the other links of the page with it.
            null
        }
        val page = destination?.let(document::pageNumberFromLocation)
        return if (page != null && page in 0 until pageCount) LinkTarget.Page(PageIndex(page), pointOf(destination)) else null
    }

    /** The top left of the view [destination] asks for; null if it does not say how far down the page that is. */
    private fun pointOf(destination: LinkDestination): Point? = when (destination.type) {
        LinkDestination.LINK_DEST_XYZ,
        LinkDestination.LINK_DEST_FIT_H,
        LinkDestination.LINK_DEST_FIT_BH,
        LinkDestination.LINK_DEST_FIT_R,
        -> if (destination.y.isFinite()) Point(destination.x.takeIf { it.isFinite() } ?: 0f, destination.y) else null
        else -> null
    }

    private companion object {
        const val FILE = "file://"
        const val WEBSITE_AS_FILE = FILE + "www."

        const val MAX_ADDRESS_LENGTH = 8_192
    }
}

/**
 * Reads the outline of a document one entry at a time, so it can be [aborted] and a file cannot make it endless: no more
 * than [MAX_ENTRIES] entries, nested no deeper than [MAX_DEPTH]. (MuPDF refuses outlines that go in circles.)
 */
internal class OutlineReader(private val targets: LinkTargets, private val aborted: () -> Boolean) {
    private var entries = 0

    fun read(document: Document): List<OutlineItem> {
        val iterator = document.outlineIterator() ?: return emptyList()
        return try {
            level(iterator, depth = 1)
        } finally {
            iterator.destroy()
        }
    }

    private fun level(iterator: OutlineIterator, depth: Int): List<OutlineItem> {
        val items = mutableListOf<OutlineItem>()
        do {
            val item = iterator.item() ?: break
            entries++
            val title = item.title.orEmpty().clipped()
            val target = targets.of(item.uri)
            items += OutlineItem(title, target, if (depth < MAX_DEPTH) below(iterator, depth) else emptyList())
        } while (entries < MAX_ENTRIES && !aborted() && iterator.next() == OutlineIterator.ITERATOR_AT_ITEM)
        return items
    }

    /** The entries below the one [iterator] is at, where it returns to. */
    private fun below(iterator: OutlineIterator, depth: Int): List<OutlineItem> {
        val moved = iterator.down()
        val children = if (moved == OutlineIterator.ITERATOR_AT_ITEM && entries < MAX_ENTRIES) level(iterator, depth + 1) else emptyList()
        if (moved != OutlineIterator.ITERATOR_DID_NOT_MOVE) iterator.up()
        return children
    }

    private fun String.clipped(): String = when {
        length <= MAX_TITLE_LENGTH -> this
        // Never half of a character that takes two.
        this[MAX_TITLE_LENGTH - 1].isHighSurrogate() -> take(MAX_TITLE_LENGTH - 1)
        else -> take(MAX_TITLE_LENGTH)
    }

    private companion object {
        /** Several times the largest real ones. */
        const val MAX_ENTRIES = 50_000
        const val MAX_DEPTH = 64
        const val MAX_TITLE_LENGTH = 1_000
    }
}
