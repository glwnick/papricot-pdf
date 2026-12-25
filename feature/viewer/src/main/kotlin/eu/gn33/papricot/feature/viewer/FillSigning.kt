// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalResources
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.feature.viewer.canvas.AnnotationSelection
import eu.gn33.papricot.feature.viewer.canvas.CanvasDrawing
import eu.gn33.papricot.feature.viewer.canvas.CanvasStamps
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PendingDrawings
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.pagePointAt
import kotlinx.coroutines.CoroutineScope
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Where a signature goes on [page]: into [area], a signature field's, or around it where it has no size. */
@Immutable
internal data class SigningPlace(val page: Int, val area: Rect) {
    val isField: Boolean get() = area.width > 0f && area.height > 0f

    companion object {
        private const val BOTTOM = 3

        /** Kept while the reader makes a signature on another screen, and while the activity is recreated. */
        val Saver: Saver<SigningPlace?, Any> = listSaver(
            save = { place -> place?.run { listOf(page, area.left, area.top, area.right, area.bottom) }.orEmpty() },
            restore = { kept ->
                if (kept.isEmpty()) {
                    null
                } else {
                    val sides = kept.drop(1).map { it as Float }
                    SigningPlace(kept.first() as Int, Rect(sides[0], sides[1], sides[2], sides[BOTTOM]))
                }
            },
        )
    }
}

/**
 * Choosing a signature to place, which the app shows its saved signatures for: whether the day's date goes [withDate] it,
 * which [onWithDateChange] changes, and what choosing one ([onChoose]) or none ([onDismiss]) does.
 */
class SignatureChoice(
    val withDate: Boolean,
    val onWithDateChange: (Boolean) -> Unit,
    val onChoose: (picture: StampPicture, kind: SignatureKind) -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * Signing [document] by hand in Fill & Sign mode (docs/adr/0058-placing-signatures.md): a place is [asking] for a signature,
 * and the one chosen is placed there as a stamp, [placed]'s selection, to move, resize, flatten or delete. Only used on
 * the main thread.
 */
@Stable
internal class FillSigning(
    private val document: ShownDocument,
    scope: CoroutineScope,
    asking: MutableState<SigningPlace?> = mutableStateOf(null),
) {
    /** The place the reader is choosing a signature for. */
    var asking: SigningPlace? by asking
        private set

    /** The signature or other stamp selected. */
    val placed = AnnotateSelect(document, scope)

    /** Asks for a signature to go in the middle of what [canvas] shows. */
    fun ask(canvas: DocumentCanvasState) {
        val shown = canvas.viewport
        val middle = Offset(shown.width / 2f, (shown.topPadding + shown.clearBottom) / 2f)
        val (page, at) = canvas.pagePointAt(middle) ?: return
        ask(SigningPlace(page, Rect(at.x, at.y, at.x, at.y)))
    }

    fun ask(place: SigningPlace) {
        placed.clear()
        asking = place
    }

    fun dismiss() {
        asking = null
    }

    /** Gives up the selection, leaving the signature where it is. */
    fun clear() = placed.clear()

    /** Places [picture], a signature or initials ([kind]), where one was asked for, with the day's date if [withDate]. */
    fun place(picture: StampPicture, kind: SignatureKind, withDate: Boolean, resources: Resources) {
        val place = asking ?: return
        asking = null
        val date = if (withDate) today(resources.configuration.locales[0]) else ""
        val signature = Stamp.Signature(
            picture.bytes,
            resources.getString(if (kind == SignatureKind.Initials) R.string.viewer_sign_initials else R.string.viewer_sign_signature),
            date.take(Stamp.MAX_WORDS).trim(),
        )
        val box = if (place.isField) place.area else boxFor(place, picture, kind, withDate)
        placed.add(place.page, DocumentEdit.AddStamp(PageIndex(place.page), box, signature))
    }

    /**
     * The day's date as [locale] writes it; in numbers only where it would take a font of thousands of characters, which
     * the file would have to carry whole.
     */
    private fun today(locale: Locale): String {
        val now = Date()
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(now)
        return if (date.any { Character.isIdeographic(it.code) }) DateFormat.getDateInstance(DateFormat.SHORT, locale).format(now) else date
    }

    private fun boxFor(place: SigningPlace, picture: StampPicture, kind: SignatureKind, withDate: Boolean): Rect {
        val ratio = picture.height.toFloat() / picture.width
        val width = minOf(if (kind == SignatureKind.Initials) INITIALS_WIDTH else SIGNATURE_WIDTH, MAX_HEIGHT / ratio)
        val height = width * ratio + if (withDate) DATE_ROOM else 0f
        return boxAround(Point(place.area.left, place.area.top), document.pageSizes[place.page], width, height)
    }

    /** What the canvas moves and resizes the selection with, showing [menu] by it; null while nothing is selected. */
    fun drawing(menu: @Composable () -> Unit): CanvasDrawing? {
        if (!placed.isActive) return null
        val tool = placed.selecting(onlyFrame = true, menu)
        return CanvasDrawing(NO_STROKES, stylusOnly = false, PendingDrawings(), onStroke = {}, tool)
    }

    /** The stamps on the pages, to select with a tap, named as [resources] say. */
    fun stamps(resources: Resources): CanvasStamps = CanvasStamps(
        document.contents.notes,
        describe = { stamp ->
            val words = stamp.content.text.lines().filter { it.isNotBlank() }
            if (words.isEmpty()) resources.getString(R.string.viewer_sign_stamp) else words.joinToString()
        },
        onStamp = { page, stamp -> placed.select(AnnotationSelection.of(page, listOf(stamp))) },
    )

    private companion object {
        /** How wide a signature and initials are placed, in points: two inches and one, as people write them. */
        const val SIGNATURE_WIDTH = 144f
        const val INITIALS_WIDTH = 72f

        /** How high a narrow one is placed at most. */
        const val MAX_HEIGHT = 72f

        /** The room for the date below. */
        const val DATE_ROOM = 14f

        /** Nothing is drawn with it: the selection is all pointers take. */
        val NO_STROKES = StrokeStyle(color = 0, width = 1f, opacity = 1f)
    }
}

/** While a place asks for a signature: the app's signatures to choose from, shown by [picker]. */
@Composable
internal fun ChooseSignature(signing: FillSigning, annotating: AnnotatingSettings, picker: @Composable (SignatureChoice) -> Unit) {
    if (signing.asking == null) return
    val resources = LocalResources.current
    val withDate = annotating.value.signatureDate
    picker(
        SignatureChoice(
            withDate = withDate,
            onWithDateChange = { on -> annotating.change { it.copy(signatureDate = on) } },
            onChoose = { picture, kind -> signing.place(picture, kind, withDate, resources) },
            onDismiss = signing::dismiss,
        ),
    )
}
