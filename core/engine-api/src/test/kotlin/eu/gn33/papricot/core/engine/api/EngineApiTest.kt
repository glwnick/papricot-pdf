// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.FieldFlags
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextFormat
import eu.gn33.papricot.core.model.WidgetId
import org.junit.Assert.assertThrows
import org.junit.Test

class EngineApiTest {
    private val a4 = PageSize(595f, 842f)

    @Test
    fun aPasswordIsNeverWrittenOut() {
        val fill = DocumentEdit.FillField(PageIndex(0), WidgetId(15), "4711", isPassword = true)
        assertThat(fill.toString()).doesNotContain("4711")
        val pin =
            FormWidget(WidgetId(15), Rect(0f, 0f, 10f, 10f), FieldKind.Text, "pin", value = "4711", flags = FieldFlags(password = true))
        assertThat(pin.toString()).doesNotContain("4711")
        assertThat(DocumentEdit.FillField(PageIndex(0), WidgetId(16), "visible").toString()).contains("visible")
    }

    @Test
    fun aWidgetIsBoundedAndOnlyButtonsTurnOn() {
        val text = FormWidget(WidgetId(1), Rect(0f, 0f, 10f, 10f), FieldKind.Text, "name")
        assertThrows(IllegalArgumentException::class.java) { text.copy(onState = "Yes") }
        assertThrows(IllegalArgumentException::class.java) { text.copy(value = "x".repeat(FormWidget.MAX_TEXT)) }
        assertThrows(IllegalArgumentException::class.java) { text.copy(maxLength = -1) }
        assertThrows(IllegalArgumentException::class.java) {
            DocumentEdit.FillField(PageIndex(0), WidgetId(1), "x".repeat(FormWidget.MAX_TEXT + 1))
        }
        val box = FormWidget(WidgetId(2), Rect(0f, 0f, 10f, 10f), FieldKind.Checkbox, "agree", value = "Yes", onState = "Yes")
        assertThat(box.isOn).isTrue()
        assertThat(box.copy(flags = FieldFlags(readOnly = true)).isFillable).isFalse()
        assertThat(box.copy(kind = FieldKind.Signature, onState = null).isFillable).isFalse()
    }

    @Test
    fun onlyListsHaveValuesChosenAndOnlyDateFieldsAPattern() {
        val text = FormWidget(WidgetId(1), Rect(0f, 0f, 10f, 10f), FieldKind.Text, "since")
        assertThrows(IllegalArgumentException::class.java) { text.copy(chosen = listOf("a")) }
        assertThrows(IllegalArgumentException::class.java) { text.copy(datePattern = "dd/mm/yyyy") }
        assertThat(text.copy(format = TextFormat.Date, datePattern = "dd/mm/yyyy").datePattern).isEqualTo("dd/mm/yyyy")
        val list = FormWidget(WidgetId(2), Rect(0f, 0f, 10f, 10f), FieldKind.ListBox, "size", chosen = listOf("M"))
        assertThrows(IllegalArgumentException::class.java) { list.copy(chosen = listOf("x".repeat(FormWidget.MAX_TEXT))) }
        assertThrows(IllegalArgumentException::class.java) { DocumentEdit.ChooseOptions(PageIndex(0), WidgetId(2), listOf("M", "M")) }
        assertThrows(IllegalArgumentException::class.java) {
            DocumentEdit.ChooseOptions(PageIndex(0), WidgetId(2), List(FormWidget.MAX_OPTIONS + 1) { "$it" })
        }
    }

    @Test
    fun passwordNeverAppearsInText() {
        val password = DocumentPassword("s3cret")
        assertThat(password.toString()).doesNotContain("s3cret")
        assertThat("$password").doesNotContain("s3cret")
        assertThat(password.value).isEqualTo("s3cret")
    }

    @Test
    fun wholePageRequestCoversTheRoundedUpPage() {
        val request = RenderRequest.wholePage(PageIndex(0), a4, zoom = 1.5f)
        assertThat(request.region).isEqualTo(PixelRegion(0, 0, 893, 1263))
        assertThat(request.fitsInside(a4)).isTrue()
    }

    @Test
    fun regionFitsOnlyInsideTheRenderedPage() {
        fun fits(region: PixelRegion) = RenderRequest(PageIndex(0), 1f, region).fitsInside(a4)
        assertThat(fits(PixelRegion(579, 826, 16, 16))).isTrue()
        assertThat(fits(PixelRegion(580, 0, 16, 16))).isFalse()
        assertThat(fits(PixelRegion(0, 827, 16, 16))).isFalse()
    }

    @Test
    fun requestRejectsInvalidZoomAndHugeRegions() {
        val region = PixelRegion(0, 0, 10, 10)
        assertThrows(IllegalArgumentException::class.java) { RenderRequest(PageIndex(0), 0f, region) }
        assertThrows(IllegalArgumentException::class.java) { RenderRequest(PageIndex(0), -1f, region) }
        assertThrows(IllegalArgumentException::class.java) { RenderRequest(PageIndex(0), Float.NaN, region) }
        assertThrows(IllegalArgumentException::class.java) { RenderRequest(PageIndex(0), RenderRequest.MAX_ZOOM * 2, region) }
        assertThat(RenderRequest(PageIndex(0), RenderRequest.MAX_ZOOM, region).zoom).isEqualTo(64f)
        assertThrows(IllegalArgumentException::class.java) { RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 4097, 4096)) }
        assertThat(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 4096, 4096)).region.pixelCount).isEqualTo(RenderRequest.MAX_PIXELS)
    }

    @Test
    fun regionRejectsNegativeOriginAndEmptySize() {
        assertThrows(IllegalArgumentException::class.java) { PixelRegion(-1, 0, 10, 10) }
        assertThrows(IllegalArgumentException::class.java) { PixelRegion(0, -1, 10, 10) }
        assertThrows(IllegalArgumentException::class.java) { PixelRegion(0, 0, 0, 10) }
        assertThrows(IllegalArgumentException::class.java) { PixelRegion(0, 0, 10, 0) }
        assertThat(PixelRegion(5, 6, 10, 20).right).isEqualTo(15)
        assertThat(PixelRegion(5, 6, 10, 20).bottom).isEqualTo(26)
    }

    @Test
    fun searchHitBoundsCoverEveryLine() {
        val hit = SearchHit(listOf(Quad.of(Rect(100f, 10f, 200f, 20f)), Quad.of(Rect(0f, 22f, 50f, 32f))), SearchExcerpt("a", 0, 1))
        assertThat(hit.bounds).isEqualTo(Rect(0f, 10f, 200f, 32f))
        assertThrows(IllegalArgumentException::class.java) { SearchHit(emptyList(), SearchExcerpt("a", 0, 1)) }
        assertThat(Quad.of(Rect(0f, 0f, 1f, 1f)).upperRight).isEqualTo(Point(1f, 0f))
    }

    @Test
    fun byteArraySourceReadsPositionallyAndSignalsEnd() {
        val source = ByteArraySource("bytes", "0123456789".encodeToByteArray())
        val buffer = ByteArray(8)
        assertThat(source.size).isEqualTo(10)
        assertThat(source.read(position = 3, buffer = buffer, offset = 1, length = 4)).isEqualTo(4)
        assertThat(buffer.copyOfRange(1, 5).decodeToString()).isEqualTo("3456")
        assertThat(source.read(position = 8, buffer = buffer, offset = 0, length = 8)).isEqualTo(2)
        assertThat(buffer.copyOfRange(0, 2).decodeToString()).isEqualTo("89")
        assertThat(source.read(position = 10, buffer = buffer, offset = 0, length = 8)).isEqualTo(-1)
        assertThrows(IllegalArgumentException::class.java) { source.read(position = 0, buffer = buffer, offset = 6, length = 4) }
        assertThrows(IllegalArgumentException::class.java) { source.read(position = -1, buffer = buffer, offset = 0, length = 1) }
    }

    @Test
    fun damagedExceptionNamesTheOneBasedPage() {
        assertThat(DocumentDamagedException(PageIndex(4)).message).isEqualTo("Page 5 is damaged")
        assertThat(DocumentDamagedException(null).message).isEqualTo("The document is damaged")
    }

    @Test
    fun aMoveRefusesPlacementsThatAreNotBoxes() {
        val box = Rect(10f, 10f, 50f, 30f)
        fun move(to: Rect, from: Rect = box) = DocumentEdit.MoveAnnotations(PageIndex(0), listOf(AnnotationId(1)), Placement(from, to))
        assertThrows(IllegalArgumentException::class.java) { move(Rect(Float.NaN, 10f, 50f, 30f)) }
        assertThrows(IllegalArgumentException::class.java) { move(Rect(10f, 10f, Float.POSITIVE_INFINITY, 30f)) }
        assertThrows(IllegalArgumentException::class.java) { move(Rect(50f, 10f, 10f, 30f)) }
        assertThrows(IllegalArgumentException::class.java) { move(Rect(10f, 10f, 10f, 30f)) }
        assertThrows(IllegalArgumentException::class.java) { move(box, from = Rect(10f, 30f, 50f, 10f)) }
        assertThat(move(Rect(0f, 0f, 80f, 20f)).placement.resizes).isTrue()
        // A box without width, as a vertical line has, moves.
        assertThat(move(Rect(20f, 10f, 20f, 30f), from = Rect(10f, 10f, 10f, 30f)).placement.resizes).isFalse()
    }
}
