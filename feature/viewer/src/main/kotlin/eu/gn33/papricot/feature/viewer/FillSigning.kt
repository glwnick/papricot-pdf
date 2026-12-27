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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalResources
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.feature.viewer.canvas.AnnotationSelection
import eu.gn33.papricot.feature.viewer.canvas.CanvasDrawing
import eu.gn33.papricot.feature.viewer.canvas.CanvasShaping
import eu.gn33.papricot.feature.viewer.canvas.CanvasStamps
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.DrawnShape
import eu.gn33.papricot.feature.viewer.canvas.PendingDrawings
import eu.gn33.papricot.feature.viewer.canvas.ShapeDraft
import eu.gn33.papricot.feature.viewer.canvas.ShapeKind
import eu.gn33.papricot.feature.viewer.canvas.ShapeStyle
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.pagePointAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Where a signature goes on [page]: into [area], that of the signature field [widget] or drawn, or around it where it has no size. */
@Immutable
internal data class SigningPlace(val page: Int, val area: Rect, val widget: WidgetId? = null) {
    val isField: Boolean get() = area.width > 0f && area.height > 0f

    companion object {
        private const val BOTTOM = 3
        private const val SIDES = 4

        /** For a place that is no field's; ids are object numbers, from 1. */
        private const val NO_WIDGET = 0

        /** Kept while the reader makes a signature on another screen, and while the activity is recreated. */
        val Saver: Saver<SigningPlace?, Any> = listSaver(
            save = { place ->
                place?.run {
                    listOf(
                        page,
                        area.left,
                        area.top,
                        area.right,
                        area.bottom,
                        widget?.value ?: NO_WIDGET
                    )
                }.orEmpty()
            },
            restore = { kept ->
                if (kept.isEmpty()) {
                    null
                } else {
                    val sides = kept.drop(1).take(SIDES).map { it as Float }
                    val widget = (kept.last() as Int).takeIf { it != NO_WIDGET }
                    SigningPlace(kept.first() as Int, Rect(sides[0], sides[1], sides[2], sides[BOTTOM]), widget?.let(::WidgetId))
                }
            },
        )
    }
}

/**
 * Choosing a signature to place, which the app shows its saved signatures for: whether the day's date goes [withDate] it,
 * which [onWithDateChange] changes, and what choosing one ([onChoose]), signing digitally instead ([onDigital], null where
 * the document does not allow it) or neither ([onDismiss]) does.
 */
class SignatureChoice(
    val withDate: Boolean,
    val onWithDateChange: (Boolean) -> Unit,
    val onChoose: (picture: StampPicture, kind: SignatureKind) -> Unit,
    val onDigital: (() -> Unit)?,
    val onDismiss: () -> Unit,
)

/**
 * What signing takes from the rest of the app: [picker] shows the saved signatures to choose one from, and [onDigital] the
 * screen that signs the document digitally, [ViewerUiState.toSign] (docs/adr/0061-signing-flow.md).
 */
class SigningScreens(val picker: @Composable (SignatureChoice) -> Unit = {}, val onDigital: () -> Unit = {})

/** How far the reader is with signing: the place [asking] for a signature, or [drawing] the box a digital one goes in. */
internal class SigningProgress(
    val asking: MutableState<SigningPlace?> = mutableStateOf(null),
    val drawing: MutableState<Boolean> = mutableStateOf(false),
)

/** [SigningProgress] in [document] that stays when the screen turns. */
@Composable
internal fun rememberSigningProgress(document: ShownDocument): SigningProgress {
    val asking = rememberSaveable(document, stateSaver = SigningPlace.Saver.whilePagesStay(document)) { mutableStateOf(null) }
    val drawing = rememberSaveable(document) { mutableStateOf(false) }
    return remember(asking, drawing) { SigningProgress(asking, drawing) }
}

/**
 * Signing [document] by hand in Fill & Sign mode (docs/adr/0058-placing-signatures.md): a place is [asking] for a signature,
 * and the one chosen is placed there as a stamp, [placed]'s selection, to move, resize, flatten or delete. Only used on
 * the main thread.
 */
@Stable
internal class FillSigning(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    progress: SigningProgress = SigningProgress(),
) {
    /** The place the reader is choosing a signature for. */
    var asking: SigningPlace? by progress.asking
        private set

    /** Whether the reader is drawing the box a digital signature goes in. */
    var drawing: Boolean by progress.drawing
        private set

    /** The signature or other stamp selected. */
    val placed = AnnotateSelect(document, scope)

    /** Asks for a signature to go in the middle of what [canvas] shows. */
    fun ask(canvas: DocumentCanvasState) {
        val (page, at) = middleOf(canvas) ?: return
        ask(SigningPlace(page, Rect(at.x, at.y, at.x, at.y)))
    }

    fun ask(place: SigningPlace) {
        placed.clear()
        drawing = false
        asking = place
    }

    private fun middleOf(canvas: DocumentCanvasState): Pair<Int, Point>? {
        val shown = canvas.viewport
        return canvas.pagePointAt(Offset(shown.width / 2f, (shown.topPadding + shown.clearBottom) / 2f))
    }

    /** Gives up choosing a signature, or drawing the box for one. */
    fun dismiss() {
        asking = null
        drawing = false
    }

    /** Whether the document may be signed digitally at the place asking: a certified one only in its own fields, if at all. */
    val canSignDigitally: Boolean
        get() = when (document.properties.info.certification) {
            null -> true
            Certification.NoChanges -> false
            Certification.Forms, Certification.FormsAndAnnotations -> asking?.widget != null
        }

    /** Signs digitally at the place asking: [show]s the screen that does if it is a field, else has a box drawn first. */
    fun digitally(show: () -> Unit) {
        val place = asking ?: return
        asking = null
        if (place.widget == null) drawing = true else sign(place, show)
    }

    /** The box for a digital signature was drawn between two corners of [shape]; one too small to read becomes larger. */
    private fun drawn(shape: DrawnShape, show: () -> Unit) {
        val across = shape.points.map { it.x }
        val down = shape.points.map { it.y }
        val box = Rect(across.min(), down.min(), across.max(), down.max())
        val middle = Point((box.left + box.right) / 2, (box.top + box.bottom) / 2)
        val width = maxOf(box.width, MIN_BOX_WIDTH)
        val height = maxOf(box.height, MIN_BOX_HEIGHT)
        sign(SigningPlace(shape.page, boxAround(middle, document.pageSizes[shape.page], width, height)), show)
    }

    /** Puts the box for a digital signature in the middle of what [canvas] shows, for whoever cannot draw it. */
    fun drawInMiddle(canvas: DocumentCanvasState, show: () -> Unit) {
        val (page, at) = middleOf(canvas) ?: return
        sign(SigningPlace(page, boxAround(at, document.pageSizes[page], BOX_WIDTH, BOX_HEIGHT)), show)
    }

    private fun sign(place: SigningPlace, show: () -> Unit) {
        drawing = false
        document.file.beforeItLeaves { scope.launch { document.file.startSigning(place, show) } }
    }

    /** What the box for a digital signature is drawn with, then [show]ing the screen that signs. */
    fun boxDrawing(show: () -> Unit): CanvasDrawing? {
        if (!drawing) return null
        val tool = CanvasShaping(ShapeKind.Rectangle, ShapeStyle(BOX_COLOR, BOX_LINE, opacity = 1f), ShapeDraft()) { drawn(it, show) }
        return CanvasDrawing(NO_STROKES, stylusOnly = false, PendingDrawings(), onStroke = {}, tool)
    }

    /** The pages moved: the place asking for a signature goes with its page, or away with it. */
    fun pagesMoved(pages: MovedPages) {
        asking = asking?.let { place -> pages.of(place.page)?.let { place.copy(page = it) } }
        placed.pagesMoved(pages)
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
        val box = if (place.isField) place.area else boxFor(place, document.pageSizes[place.page], picture, kind, withDate)
        placed.add(place.page, DocumentEdit.AddStamp(PageIndex(place.page), box, signature))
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
        describe = { _, stamp ->
            val words = stamp.content.text.lines().filter { it.isNotBlank() }
            if (words.isEmpty()) resources.getString(R.string.viewer_sign_stamp) else words.joinToString()
        },
        onStamp = { page, stamp -> placed.select(AnnotationSelection.of(page, listOf(stamp))) },
    )

    private companion object {
        /** The smallest box a digital signature is made in, in points, and the one placed for the reader. */
        const val MIN_BOX_WIDTH = 72f
        const val MIN_BOX_HEIGHT = 28f
        const val BOX_WIDTH = 200f
        const val BOX_HEIGHT = 64f

        /** The box is drawn as on paper, in black, which the reading colors change with the page's. */
        const val BOX_COLOR = 0
        const val BOX_LINE = 1.5f

        /** Nothing is drawn with it: the selection is all pointers take. */
        val NO_STROKES = StrokeStyle(color = 0, width = 1f, opacity = 1f)
    }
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

/** Where [picture] goes around the middle of [place] on a page of [size], with room for the date if [withDate]. */
private fun boxFor(
    place: SigningPlace,
    size: PageSize,
    picture: StampPicture,
    kind: SignatureKind,
    withDate: Boolean,
): Rect {
    val ratio = picture.height.toFloat() / picture.width
    val width = minOf(if (kind == SignatureKind.Initials) INITIALS_WIDTH else SIGNATURE_WIDTH, MAX_HEIGHT / ratio)
    val height = width * ratio + if (withDate) DATE_ROOM else 0f
    return boxAround(Point(place.area.left, place.area.top), size, width, height)
}

/** While a place asks for a signature: the app's signatures to choose from, shown by one of [screens]. */
@Composable
internal fun ChooseSignature(signing: FillSigning, annotating: AnnotatingSettings, screens: SigningScreens) {
    if (signing.asking == null) return
    val resources = LocalResources.current
    val withDate = annotating.value.signatureDate
    screens.picker(
        SignatureChoice(
            withDate = withDate,
            onWithDateChange = { on -> annotating.change { it.copy(signatureDate = on) } },
            onChoose = { picture, kind -> signing.place(picture, kind, withDate, resources) },
            onDigital = if (signing.canSignDigitally) ({ signing.digitally(screens.onDigital) }) else null,
            onDismiss = signing::dismiss,
        ),
    )
}

/** How wide a signature and initials are placed, in points: two inches and one, as people write them. */
private const val SIGNATURE_WIDTH = 144f
private const val INITIALS_WIDTH = 72f

/** How high a narrow one is placed at most. */
private const val MAX_HEIGHT = 72f

/** The room for the date below. */
private const val DATE_ROOM = 14f
