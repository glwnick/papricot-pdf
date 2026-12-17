// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Where flattening puts an annotation's appearance: as MuPDF's `pdf_annot_transform` places it. */
class AnnotationTransformTest {
    private fun assertNear(actual: PdfMatrix, vararg expected: Float) = assertNear(actual.values, expected.toList())

    private fun assertNear(actual: PdfBox, vararg expected: Float) =
        assertNear(listOf(actual.x0, actual.y0, actual.x1, actual.y1), expected.toList())

    private fun assertNear(actual: List<Float>, expected: List<Float>) {
        assertThat(actual.size).isEqualTo(expected.size)
        actual.zip(expected).forEach { (a, e) -> assertThat(a).isWithin(TOLERANCE).of(e) }
    }

    @Test
    fun anAppearanceFillsItsRectangle() {
        val matrix = AnnotationTransform.of(PdfBox(100f, 200f, 300f, 250f), PdfBox(0f, 0f, 100f, 25f), PdfMatrix.IDENTITY, 0, 0)
        assertNear(matrix, 2f, 0f, 0f, 2f, 100f, 200f)
    }

    @Test
    fun theFormsOwnMatrixAndAnOffsetBoxCount() {
        // A box from (10, 10) scaled by half: 50 by 25 points, placed at the rectangle's corner.
        val form = PdfMatrix(0.5f, 0f, 0f, 0.5f, 0f, 0f)
        val box = PdfBox(10f, 10f, 110f, 60f)
        val matrix = AnnotationTransform.of(PdfBox(0f, 0f, 50f, 25f), box, form, 0, 0)
        assertNear(matrix, 1f, 0f, 0f, 1f, -5f, -5f)
        assertNear((form then matrix).map(box), 0f, 0f, 50f, 25f)
    }

    @Test
    fun aNoZoomAppearanceKeepsItsSizeAtTheTopLeft() {
        // A note's 16-point icon in a 100-point rectangle: drawn 16 points wide at its top left, not stretched.
        val noZoom = PDFAnnotation.IS_NO_ZOOM
        val matrix = AnnotationTransform.of(PdfBox(50f, 400f, 150f, 500f), PdfBox(0f, 0f, 16f, 16f), PdfMatrix.IDENTITY, noZoom, 0)
        assertNear(matrix, 1f, 0f, 0f, 1f, 50f, 484f)
    }

    @Test
    fun aNoRotateAppearanceTurnsBackOnATurnedPage() {
        val flags = PDFAnnotation.IS_NO_ZOOM or PDFAnnotation.IS_NO_ROTATE
        val icon = PdfBox(0f, 0f, 16f, 16f)
        val matrix = AnnotationTransform.of(PdfBox(50f, 400f, 66f, 416f), icon, PdfMatrix.IDENTITY, flags, 90)
        // Turned a quarter about its top left corner (50, 416), as MuPDF draws it: below that corner now.
        assertNear(matrix.map(icon), 50f, 416f, 66f, 432f)
        // Without no-rotate, the page's turn does not matter.
        assertNear(AnnotationTransform.of(PdfBox(50f, 400f, 66f, 416f), icon, PdfMatrix.IDENTITY, 0, 90), 1f, 0f, 0f, 1f, 50f, 400f)
    }

    @Test
    fun aFlatAppearanceIsNotDividedByZero() {
        val matrix = AnnotationTransform.of(PdfBox(0f, 0f, 10f, 10f), PdfBox(0f, 5f, 10f, 5f), PdfMatrix.IDENTITY, 0, 0)
        assertThat(matrix.values.all { it.isFinite() }).isTrue()
    }

    @Test
    fun rectanglesAndMatricesAreReadAsPdfWritesThem() {
        assertThat(PdfBox.of(listOf(10f, 20f, 0f, 5f))).isEqualTo(PdfBox(0f, 5f, 10f, 20f))
        assertThat(PdfBox.of(listOf(1f, 2f, 3f))).isNull()
        assertThat(PdfMatrix.of(listOf(1f, 2f, 3f, 4f, 5f, 6f))).isEqualTo(PdfMatrix(1f, 2f, 3f, 4f, 5f, 6f))
        assertThat(PdfMatrix.of(null)).isNull()
    }

    private companion object {
        const val TOLERANCE = 1e-4f
    }
}
