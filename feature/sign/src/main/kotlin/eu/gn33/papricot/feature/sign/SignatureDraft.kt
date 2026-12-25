// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.annotation.FontRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.res.ResourcesCompat
import androidx.ink.strokes.Stroke
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.storage.StampPictures
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** How a signature is made. */
internal enum class SignatureWay(@StringRes val title: Int) {
    Draw(R.string.sign_draw),
    Type(R.string.sign_type),
    Picture(R.string.sign_picture),
}

/** The colors signatures are written in. */
internal enum class InkColor(val rgb: Int, @StringRes val title: Int) {
    Black(INK_BLACK, R.string.sign_ink_black),
    Blue(INK_BLUE, R.string.sign_ink_blue),
}

private const val INK_BLACK = 0x111111
private const val INK_BLUE = 0x1A3E9C

/** The handwriting fonts typed signatures are written in (app/third-party.toml); other scripts take Android's own fonts. */
internal enum class Handwriting(@FontRes val font: Int, val title: String) {
    GreatVibes(R.font.great_vibes, "Great Vibes"),
    DancingScript(R.font.dancing_script, "Dancing Script"),
    MarckScript(R.font.marck_script, "Marck Script"),
    Caveat(R.font.caveat, "Caveat"),
}

/**
 * A signature being made (docs/adr/0057-signature-vault.md): what is drawn, typed or imported so far, each way keeping its
 * own while the user looks at another. One made [forDocument] is placed in the document it is made for once it is ready,
 * and saved too if the user chose to [keep] it. Only in memory. Used on the main thread.
 */
@Stable
internal class SignatureDraft(
    private val scope: CoroutineScope,
    private val background: CoroutineDispatcher = Dispatchers.Default,
    val forDocument: Boolean = false,
    keep: Boolean = true,
) {
    var keep: Boolean by mutableStateOf(keep)

    var kind: SignatureKind by mutableStateOf(SignatureKind.Signature)
    var way: SignatureWay by mutableStateOf(SignatureWay.Draw)

    var color: InkColor by mutableStateOf(InkColor.Black)
        private set

    var strokes: List<Stroke> by mutableStateOf(emptyList())
        private set

    var text: String by mutableStateOf("")
        private set

    var handwriting: Handwriting by mutableStateOf(Handwriting.GreatVibes)

    /** The signature found in the picture picked; null without one. */
    var found: Pixels? by mutableStateOf(null)
        private set

    /** How much of the picture's background is taken out ([SignatureCleanup]). */
    var strength: Float by mutableFloatStateOf(SignatureCleanup.DEFAULT_STRENGTH)
        private set

    /** Whether a picture is being read. */
    var reading: Boolean by mutableStateOf(false)
        private set

    /** What went wrong with the last picture; null if nothing did. */
    @get:StringRes
    var problem: Int? by mutableStateOf(null)
        private set

    private var source: Pixels? = null
    private var job: Job? = null

    /** Whether there is something to save. */
    val isReady: Boolean
        get() = when (way) {
            SignatureWay.Draw -> strokes.isNotEmpty()
            SignatureWay.Type -> text.isNotBlank()
            SignatureWay.Picture -> found != null && !reading
        }

    fun addStroke(stroke: Stroke) {
        strokes += stroke
    }

    fun undoStroke() {
        strokes = strokes.dropLast(1)
    }

    fun clearStrokes() {
        strokes = emptyList()
    }

    fun chooseColor(chosen: InkColor) {
        color = chosen
        strokes = strokes.map { it.inColor(chosen.rgb) }
    }

    fun type(typed: String) {
        text = typed.replace('\n', ' ').take(MAX_TEXT)
    }

    /** Reads the picture at [uri] and finds the signature in it. */
    fun usePicture(resolver: ContentResolver, uri: Uri) = search {
        source = withContext(Dispatchers.IO) { StampPictures.pixels(resolver, uri, SignaturePictures.MAX_SIDE) }
            .let { (argb, width, height) -> Pixels(argb, width, height) }
    }

    fun changeStrength(changed: Float) {
        strength = changed
        if (source != null) search {}
    }

    private fun search(read: suspend () -> Unit) {
        job?.cancel()
        reading = true
        problem = null
        job = scope.launch {
            try {
                read()
                val picture = checkNotNull(source)
                val signature = withContext(background) { SignatureCleanup.signatureIn(picture, strength) }
                found = signature
                if (signature == null) problem = R.string.sign_picture_empty
            } catch (expected: IOException) {
                problem = R.string.sign_picture_unreadable
            } catch (expected: SecurityException) {
                problem = R.string.sign_picture_unreadable
            }
            // Not when cancelled: the search that took over is still reading.
            reading = false
        }
    }

    /** The signature's picture as it is now; null if there is nothing to see in it. */
    suspend fun picture(context: Context): StampPicture? {
        val (drawn, typed, seen) = Triple(strokes, text.trim(), found)
        val font = handwriting.font
        val ink = color.rgb
        val chosen = way
        return withContext(background) {
            when (chosen) {
                SignatureWay.Draw -> SignaturePictures.of(drawn)
                SignatureWay.Type -> SignaturePictures.of(typed, checkNotNull(ResourcesCompat.getFont(context, font)), ink)
                SignatureWay.Picture -> seen?.let(SignaturePictures::of)
            }
        }
    }

    companion object {
        const val MAX_TEXT: Int = 60
    }
}
