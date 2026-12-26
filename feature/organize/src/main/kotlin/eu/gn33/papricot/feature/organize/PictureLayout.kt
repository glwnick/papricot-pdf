// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.PicturePage

/** The size of the pages pictures are put on. */
internal enum class PictureSize { A4, Letter, AsPicture }

/** How pages of paper lie. */
internal enum class PictureDirection { AsPicture, Portrait, Landscape }

/** The empty edge around a picture, in [points]. */
internal enum class PictureMargin(val points: Float) { None(0f), Small(QUARTER_INCH), Large(THREE_QUARTERS) }

private const val QUARTER_INCH = 18f
private const val THREE_QUARTERS = 54f

/** What the pages are like that pictures are put on. */
internal data class PictureLayout(
    val size: PictureSize,
    val direction: PictureDirection = PictureDirection.AsPicture,
    val margin: PictureMargin = PictureMargin.None,
) {
    /** The page for a picture of [width] by [height] pixels. */
    fun pageFor(width: Int, height: Int): PicturePage {
        val paper = when (size) {
            PictureSize.A4 -> A4
            PictureSize.Letter -> LETTER
            PictureSize.AsPicture -> return aroundPicture(width, height)
        }
        return when (direction) {
            PictureDirection.AsPicture -> PicturePage.fitted(width, height, paper, margin.points)
            PictureDirection.Portrait -> PicturePage.fitted(width, height, paper, margin.points, stays = true)
            PictureDirection.Landscape ->
                PicturePage.fitted(width, height, PageSize(paper.height, paper.width), margin.points, stays = true)
        }
    }

    /**
     * A page of the shape of the picture, which is as long as A4 paper: pixels say nothing of a size on paper, and what cameras
     * claim makes pages of a meter or more.
     */
    private fun aroundPicture(width: Int, height: Int): PicturePage {
        val scale = A4.height / maxOf(width, height)
        val (across, down) = width * scale to height * scale
        val edge = margin.points
        val page = PageSize(
            (across + edge * 2).coerceAtLeast(DocumentEdit.MIN_PAGE_SIDE),
            (down + edge * 2).coerceAtLeast(DocumentEdit.MIN_PAGE_SIDE),
        )
        return PicturePage(page, (page.width - across) / 2, (page.height - down) / 2, across, down)
    }

    /** This as one text, to be read again by [of]. */
    override fun toString(): String = "$size $direction $margin"

    companion object {
        /** On the paper of where the reader is, as large as they can be. */
        fun local() = PictureLayout(if (localPaper() == A4) PictureSize.A4 else PictureSize.Letter)

        /** What was written as [text]; null for anything else. */
        fun of(text: String): PictureLayout? = try {
            val (size, direction, margin) = text.split(' ')
            PictureLayout(PictureSize.valueOf(size), PictureDirection.valueOf(direction), PictureMargin.valueOf(margin))
        } catch (expected: IllegalArgumentException) {
            null
        } catch (expected: IndexOutOfBoundsException) {
            null
        }
    }
}
