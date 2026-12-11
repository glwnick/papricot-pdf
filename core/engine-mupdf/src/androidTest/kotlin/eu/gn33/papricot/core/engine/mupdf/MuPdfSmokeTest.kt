// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proves the vendored MuPDF build works on a device: the native library loads, a PDF opens,
 * text is extracted and a page renders with the expected content.
 * Uses smoke.pdf: page 1 has the text "Papricot smoke test" above a green box, page 2 says "Page two".
 */
@RunWith(AndroidJUnit4::class)
class MuPdfSmokeTest {
    private fun openSmokePdf(): Document {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets
            .open(SmokeDocument.ASSET)
            .use { it.readBytes() }
        return Document.openDocument(bytes, "application/pdf")
    }

    @Test
    fun opensDocumentAndCountsPages() {
        val document = openSmokePdf()
        try {
            assertThat(document.needsPassword()).isFalse()
            assertThat(document.countPages()).isEqualTo(2)
        } finally {
            document.destroy()
        }
    }

    @Test
    fun extractsTextFromBothPages() {
        val document = openSmokePdf()
        try {
            val texts = (0 until document.countPages()).map { index ->
                val page = document.loadPage(index)
                try {
                    page.toStructuredText().asText().trim()
                } finally {
                    page.destroy()
                }
            }
            assertThat(texts).containsExactly("Papricot smoke test", "Page two").inOrder()
        } finally {
            document.destroy()
        }
    }

    @Test
    fun rendersFirstPageWithExpectedPixels() {
        val document = openSmokePdf()
        try {
            val page = document.loadPage(0)
            try {
                val bounds = page.bounds
                assertThat(bounds.x1 - bounds.x0).isEqualTo(595f)
                assertThat(bounds.y1 - bounds.y0).isEqualTo(842f)

                // 72 dpi renders one pixel per PDF point: 595 x 842.
                val bitmap = AndroidDrawDevice.drawPage(page, 72f)
                assertThat(bitmap.width).isEqualTo(595)
                assertThat(bitmap.height).isEqualTo(842)

                // Top-left margin is white paper.
                assertThat(bitmap.getPixel(10, 10)).isEqualTo(Color.WHITE)

                // The green box spans x 72..523 and y 142..342 in top-down pixel coordinates.
                val boxPixel = bitmap.getPixel(300, 240)
                assertThat(Color.red(boxPixel)).isWithin(4).of(46)
                assertThat(Color.green(boxPixel)).isWithin(4).of(107)
                assertThat(Color.blue(boxPixel)).isWithin(4).of(64)
                bitmap.recycle()
            } finally {
                page.destroy()
            }
        } finally {
            document.destroy()
        }
    }
}
