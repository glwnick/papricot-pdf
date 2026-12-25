// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.StructuredText
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.testing.engine.TestPictures
import org.junit.Before
import org.junit.Test

/** Whatever the shape of its field, a digital signature shows all it says ([DigitalSignatureLook]). */
class DigitalSignatureLookTest {
    @Before
    fun loadEngine() {
        MuPdfDocumentEngine.loadNativeLibrary()
    }

    @Test
    fun everyLineIsWrittenInsideEveryShapeOfField() {
        val picture = TestPictures.png(120, 40, 0x1565C0)
        for ((width, height) in listOf(240f to 60f, 100f to 140f, 100f to 100f, 60f to 200f, 400f to 20f, 30f to 30f)) {
            assertShowsAll(SignatureAppearance(null, LINES), width, height)
            assertShowsAll(SignatureAppearance(picture, LINES), width, height)
        }
    }

    private fun assertShowsAll(look: SignatureAppearance, width: Float, height: Float) {
        val field = "${width.toInt()} x ${height.toInt()}, ${if (look.picture == null) "text alone" else "with a picture"}"
        val written = lettersOf(look, width, height)
        assertWithMessage(field).that(written.joinToString("") { it.c.toChar().toString() })
            .isEqualTo(LINES.joinToString("").filterNot(Char::isWhitespace))
        for (letter in written) {
            val inside = letter.quad.run {
                minOf(ul_x, ll_x) >= -SLACK && maxOf(ur_x, lr_x) <= width + SLACK &&
                    minOf(ul_y, ur_y) >= -SLACK && maxOf(ll_y, lr_y) <= height + SLACK
            }
            assertWithMessage("$field: '${letter.c.toChar()}' at ${letter.quad}").that(inside).isTrue()
        }
    }

    /** The letters [look] draws in a field of [width] by [height], without the spaces. */
    private fun lettersOf(look: SignatureAppearance, width: Float, height: Float): List<StructuredText.TextChar> {
        val list = DigitalSignatureLook.draw(look, width, height)
        val text = list.toStructuredText()
        try {
            return text.blocks.orEmpty().flatMap { it.lines.orEmpty().toList() }.flatMap { it.chars.orEmpty().toList() }
                .filterNot { it.c.toChar().isWhitespace() }
        } finally {
            text.destroy()
            list.destroy()
        }
    }

    private companion object {
        val LINES = listOf("Digitally signed by Ana Pop", "25 Dec 2026", "Reason: I agree")

        /** Characters' boxes are a little larger than what is drawn of them. */
        const val SLACK = 1f
    }
}
