// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.view.View
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An icon from a vector drawable, drawn from a small hardware bitmap with its color already applied; 24 dp unless
 * [iconSize] says otherwise, as a size on the modifier would only cut it.
 *
 * Material's `Icon` draws a vector through a cached bitmap and a color filter, a kind of drawing nothing else on a
 * document's first frame uses: compiling its GPU program cost 54 ms of opening a document on the phone emulator
 * (docs/adr/0013-viewer-bars.md). This image is drawn the way the pages and their shadow are, so it needs nothing new.
 * Rendered images are kept for the life of the process (a few kilobytes each), so a screen opened again draws its icons
 * at once. An icon not rendered yet is rendered on a background thread and appears when it is ready, a frame or so
 * later: making a hardware bitmap took 7 to 12 ms of the main thread on the phone emulator, in the first frame of
 * home (docs/adr/0017-recents.md). Icons that point a direction mirror in right-to-left layouts when their drawable is
 * `autoMirrored` (docs/design.md section 5).
 */
@Composable
fun BitmapIcon(
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    iconSize: Dp = ICON_SIZE,
) {
    val context = LocalContext.current
    val size = with(LocalDensity.current) { iconSize.roundToPx() }
    val direction = LocalLayoutDirection.current
    val key = IconKey(icon, tint, size, direction)
    var image by remember(key) { mutableStateOf(rendered[key]) }
    if (image == null) {
        LaunchedEffect(key) {
            image = withContext(Dispatchers.Default) { render(context, icon, tint, size, direction) }.also { rendered.put(key, it) }
        }
    }
    val described = if (contentDescription == null) {
        Modifier
    } else {
        Modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Image
        }
    }
    Box(
        modifier
            .size(iconSize)
            .then(described)
            .drawBehind {
                // Pixel for pixel, so without filtering.
                image?.let { drawImage(it, dstSize = IntSize(it.width, it.height), filterQuality = FilterQuality.None) }
            },
    )
}

private fun render(context: Context, icon: Int, tint: Color, size: Int, direction: LayoutDirection): ImageBitmap {
    val drawable = checkNotNull(ContextCompat.getDrawable(context, icon)) { "No drawable $icon" }.mutate()
    DrawableCompat.setLayoutDirection(
        drawable,
        if (direction == LayoutDirection.Rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,
    )
    drawable.setTint(tint.toArgb())
    val bitmap = drawable.toBitmap(size, size, Bitmap.Config.ARGB_8888)
    val hardware = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: return bitmap.also { it.prepareToDraw() }.asImageBitmap()
    bitmap.recycle()
    return hardware.asImageBitmap()
}

private data class IconKey(val icon: Int, val tint: Color, val size: Int, val direction: LayoutDirection)

/** Rendered icons, used only on the main thread (rendering itself runs elsewhere); enough for a few screens in both themes. */
private val rendered = LruCache<IconKey, ImageBitmap>(MAX_RENDERED_ICONS)

private const val MAX_RENDERED_ICONS = 64
private val ICON_SIZE = 24.dp
