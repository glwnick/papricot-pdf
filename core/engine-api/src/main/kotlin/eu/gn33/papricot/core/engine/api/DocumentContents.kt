// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageLabels

/** What a document says of itself and of its pages, as edits left it. */
interface DocumentContents {
    /**
     * What the document says of itself now: [DocumentInfo.metadata], read in full, with what only its XMP metadata has of
     * title, author, subject and keywords, and as edits left it.
     */
    suspend fun metadata(): DocumentMetadata

    /**
     * What the document holds besides what its pages show, as edits left it: how much there is of each kind there is any of
     * (docs/adr/0075-removing-hidden-data.md). [DocumentEdit.RemoveHiddenData] takes it out.
     */
    suspend fun hiddenData(): Map<HiddenData, Int>

    /**
     * What the marks for redaction in the document would take out (docs/adr/0080-redaction.md), as edits left them. Only
     * [withTitles] are the titles counted that repeat a marked text, which takes reading every marked page; else they are 0.
     */
    suspend fun pendingRedactions(withTitles: Boolean): PendingRedactions

    /** The document outline; empty if the document has none. */
    suspend fun outline(): List<OutlineItem>

    /**
     * The labels the document gives its pages, such as "iv" or "A-3"; page numbers ([PageLabels.numbers]) where it
     * gives none. Labels the engine cannot read are left out, never reported as damage: pages are still numbered.
     */
    suspend fun pageLabels(): PageLabels
}
