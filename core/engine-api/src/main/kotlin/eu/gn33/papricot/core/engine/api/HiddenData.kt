// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/** A kind of what a document can hold besides what its pages show (docs/adr/0075-removing-hidden-data.md). */
enum class HiddenData {
    /** Title, author, dates, programs and the like, of the document and of what is in it. */
    Details,

    /** Scripts, of the document, its form, its links and its pages. */
    Scripts,

    /** Files inside the document, whether listed by themselves or pinned to a page. */
    Attachments,

    /** Layers a reader does not see, with what lies on them. */
    Layers,

    /** Small pictures of the pages, which may show how they once were. */
    Thumbnails,

    /** What apps keep in the document for themselves. */
    PrivateData,

    /** The document as it was before it was last changed, still in its file. */
    EarlierVersions,

    /** Comments, drawings, stamps and marks, which a reader does see. */
    Comments,

    /** Links, which a reader does see. */
    Links,
}
