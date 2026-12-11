// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/** The kinds of areas of a page that [DocumentSession.areas] reports, each at most [max] per page. */
enum class PageAreaKind(val max: Int) {
    /**
     * The bounding boxes of the text blocks (paragraphs, or columns of lines), in reading order; none for a page without
     * text. A viewer zooms to them (ADR 0016).
     */
    TextBlocks(max = 8192),

    /**
     * Where the page shows pictures, in the order they are drawn: images in color or in more than two shades, at least half
     * opaque, as much of each as its clipping shows. Images drawn like text (image masks and one-bit images) and faint ones
     * (watermarks, effects) are left out. A reading mode keeps pictures in their own colors (ADR 0025). A page with more
     * than [max] is a pattern of tiny images, not of pictures to read.
     */
    Pictures(max = 512),
}
