// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ContentResolver
import android.content.res.Resources
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.storage.StampPictures
import eu.gn33.papricot.feature.viewer.canvas.CanvasStamping
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/**
 * The stamps the stamp tool places, in their own colors (docs/adr/0046-outline-stamps-flattening.md), by the [key] the
 * settings keep and the [pdfName] other apps know them by, as Acrobat names its business stamps.
 */
internal enum class BuiltInStamp(val key: String, val pdfName: String, @StringRes val title: Int, val color: Int) {
    Approved("approved", "SBApproved", R.string.viewer_stamp_approved, STAMP_GREEN),
    NotApproved("not-approved", "SBNotApproved", R.string.viewer_stamp_not_approved, STAMP_RED),
    Draft("draft", "SBDraft", R.string.viewer_stamp_draft, STAMP_BLUE),
    Final("final", "SBFinal", R.string.viewer_stamp_final, STAMP_BLUE),
    Completed("completed", "SBCompleted", R.string.viewer_stamp_completed, STAMP_GREEN),
    Received("received", "Received", R.string.viewer_stamp_received, STAMP_BLUE),
    ForComment("for-comment", "SBForComment", R.string.viewer_stamp_for_comment, STAMP_BLUE),
    Confidential("confidential", "SBConfidential", R.string.viewer_stamp_confidential, STAMP_RED),
    Void("void", "SBVoid", R.string.viewer_stamp_void, STAMP_RED),
    ;

    companion object {
        /** The stamp kept under [key]; the first for none or one no longer shipped. */
        fun of(key: String): BuiltInStamp = entries.firstOrNull { it.key == key } ?: Approved
    }
}

private const val STAMP_GREEN = 0x2E7D32
private const val STAMP_RED = 0xC62828
private const val STAMP_BLUE = 0x1565C0

/**
 * A picture picked to stamp with ([picture]) and whether the stamp tool places it ([placed]): kept with the open document,
 * so a new screen (as after turning the device) still has it, and never written anywhere.
 */
@Stable
internal class PickedStampPicture {
    var picture: StampPicture? by mutableStateOf(null)
    var placed: Boolean by mutableStateOf(false)
}

/**
 * The stamp tool of annotate mode (docs/adr/0046-outline-stamps-flattening.md): a tap places the chosen stamp, one of the
 * [BuiltInStamp]s, with the day's date if the settings say so, or a picture the reader picked, kept while the document is
 * open; [add] makes it. Only used on the main thread.
 */
@Stable
internal class AnnotateStamps(
    private val settings: AnnotatingSource,
    private val scope: CoroutineScope,
    private val picked: PickedStampPicture,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val add: (page: Int, bounds: Rect, stamp: Stamp) -> Unit,
) {
    /** The built-in stamp chosen, whether or not a picture is placed instead. */
    val chosen: BuiltInStamp get() = BuiltInStamp.of(settings.now().stamp)

    /** Whether built-in stamps carry the day's date. */
    val withDate: Boolean get() = settings.now().stampDate

    /** The picture picked, if one was. */
    val picture: StampPicture? get() = picked.picture

    /** Whether the stamp tool places [picture] rather than [chosen]. */
    val placesPicture: Boolean get() = picked.placed && picked.picture != null

    /** Whether a picture is being read. */
    var reading: Boolean by mutableStateOf(false)
        private set

    /** Whether the last picture picked could not be read. */
    var unreadable: Boolean by mutableStateOf(false)
        private set

    fun choose(stamp: BuiltInStamp) {
        picked.placed = false
        settings.change { it.copy(stamp = stamp.key) }
    }

    fun setWithDate(on: Boolean) = settings.change { it.copy(stampDate = on) }

    /** Places the picture picked before from now on. */
    fun choosePicture() {
        picked.placed = true
    }

    /** Reads the picture at [uri], which then is what the tool places; one that cannot be read leaves things as they were. */
    fun usePicture(resolver: ContentResolver, uri: Uri) {
        reading = true
        unreadable = false
        scope.launch {
            try {
                picked.picture = withContext(io) { StampPictures.read(resolver, uri, Stamp.MAX_PICTURE_BYTES) }
                picked.placed = true
            } catch (e: CancellationException) {
                throw e
            } catch (expected: IOException) {
                unreadable = true
            } catch (expected: SecurityException) {
                unreadable = true
            } finally {
                reading = false
            }
        }
    }

    /** What the canvas places stamps with, written as [resources] say. */
    fun stamping(resources: Resources): CanvasStamping = CanvasStamping { page, size, at ->
        val picture = picture.takeIf { placesPicture }
        if (picture == null) {
            add(page, boxAround(at, size, 1f), wordsOf(chosen, resources))
        } else {
            add(page, boxAround(at, size, picture.height.toFloat() / picture.width), Stamp.Picture(picture.bytes))
        }
    }

    /** [stamp] as words, its title in capitals in the reader's language, and the day's date below if chosen. */
    fun wordsOf(stamp: BuiltInStamp, resources: Resources): Stamp.Words {
        val locale = resources.configuration.locales[0]
        val title = resources.getString(stamp.title).uppercase(locale)
        val date = if (withDate) DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date()) else ""
        return Stamp.Words(stamp.pdfName, title.take(Stamp.MAX_WORDS).trim(), date.take(Stamp.MAX_WORDS).trim(), stamp.color)
    }

    /** What to tap. */
    @get:StringRes
    val hint: Int get() = R.string.viewer_stamp_hint

    private companion object {
        /** How wide a stamp is placed, in points: two inches, as rubber stamps are. */
        const val STAMP_WIDTH = 144f

        /**
         * The box a stamp is placed in, centered on [at] and within the page of [size], [STAMP_WIDTH] wide and [ratio] of
         * that high (words take the height they need inside it), smaller on a page too small for it.
         */
        fun boxAround(at: Point, size: PageSize, ratio: Float): Rect {
            val scale = minOf(1f, size.width / STAMP_WIDTH, size.height / (STAMP_WIDTH * ratio))
            val width = STAMP_WIDTH * scale
            val height = STAMP_WIDTH * ratio * scale
            val left = (at.x - width / 2).coerceIn(0f, size.width - width)
            val top = (at.y - height / 2).coerceIn(0f, size.height - height)
            return Rect(left, top, left + width, top + height)
        }
    }
}
