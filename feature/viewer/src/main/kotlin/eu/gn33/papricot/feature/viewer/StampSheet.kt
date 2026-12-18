// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.gn33.papricot.core.storage.StampPicture

/** Test tag of the stamp sheet's choice that picks a picture. */
internal const val STAMP_PICTURE_TAG: String = "stamp_picture"

/**
 * Which stamp [stamps]' tool places (docs/adr/0046-outline-stamps-flattening.md): one of the built-in stamps, each shown
 * as it is written on the page, the picture picked before, or a new picture picked through the system picker; and whether
 * built-in stamps carry the day's date.
 */
@Composable
internal fun StampGroup(stamps: AnnotateStamps) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) stamps.usePicture(context.contentResolver, uri)
    }
    Group(R.string.viewer_stamp_choose) {
        for (stamp in BuiltInStamp.entries) {
            val words = stamps.wordsOf(stamp, resources)
            Choice(words.title, selected = !stamps.placesPicture && stamps.chosen == stamp, onSelect = { stamps.choose(stamp) }) {
                StampSample(words.title, words.detail, stamp.color)
            }
        }
        stamps.picture?.let { picture ->
            val label = stringResource(R.string.viewer_stamp_picture_label)
            Choice(label, selected = stamps.placesPicture, onSelect = stamps::choosePicture) { PictureSample(picture) }
        }
    }
    OutlinedButton(
        onClick = { pick.launch(arrayOf("image/*")) },
        enabled = !stamps.reading,
        modifier = Modifier
            .padding(top = 8.dp)
            .testTag(STAMP_PICTURE_TAG),
    ) {
        Text(stringResource(R.string.viewer_stamp_picture))
    }
    when {
        stamps.reading -> Status(stringResource(R.string.viewer_stamp_picture_reading))
        stamps.unreadable -> Status(stringResource(R.string.viewer_stamp_picture_unreadable), MaterialTheme.colorScheme.error)
    }
    SwitchRow(
        label = R.string.viewer_stamp_with_date,
        checked = stamps.withDate,
        modifier = Modifier.padding(top = 8.dp),
        horizontalPadding = 0.dp,
        onChange = stamps::setWithDate,
    )
}

@Composable
private fun Status(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text,
        modifier = Modifier
            .padding(top = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = color,
    )
}

/**
 * A stamp as it is written on the page: [title] in bold over [detail], in a frame with round corners, all in [color], on
 * white paper, as a color dot is, so it looks the same in a dark theme. Its size does not follow the font size: its name
 * is its label.
 */
@Composable
private fun StampSample(title: String, detail: String, color: Int) {
    val ink = Color(OPAQUE or color)
    val density = LocalDensity.current
    // The stamp's look, as on the page, at any font size: its name is its label for TalkBack.
    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
        Column(
            Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White)
                .padding(4.dp)
                .border(2.dp, ink, RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = ink, style = SAMPLE_TITLE)
            if (detail.isNotEmpty()) Text(detail, color = ink, style = SAMPLE_DETAIL)
        }
    }
}

/** The picture picked, [PICTURE_SAMPLE] high in its own proportions (at most three times as wide), on white paper as it is stamped. */
@Composable
private fun PictureSample(picture: StampPicture) {
    val image = rememberSmall(picture) ?: return
    val ratio = (picture.width.toFloat() / picture.height).coerceIn(1f / MAX_SAMPLE_RATIO, MAX_SAMPLE_RATIO)
    Image(
        image,
        contentDescription = null,
        modifier = Modifier
            .height(PICTURE_SAMPLE)
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White),
    )
}

/** [picture] in a circle [size] wide, on white paper, outlined as a color dot is: what the stamp tool places. */
@Composable
internal fun PictureDot(picture: StampPicture, size: Dp) {
    val image = rememberSmall(picture)
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White)
            .border(DividerDefaults.Thickness, MaterialTheme.colorScheme.outline, CircleShape),
    ) {
        if (image != null) Image(image, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

/** [picture] decoded small enough for a sample; null if it cannot be. */
@Composable
private fun rememberSmall(picture: StampPicture): ImageBitmap? = remember(picture) {
    val options = BitmapFactory.Options().apply {
        inSampleSize = Integer.highestOneBit((maxOf(picture.width, picture.height) / PICTURE_SAMPLE_PIXELS).coerceAtLeast(1))
    }
    BitmapFactory.decodeByteArray(picture.bytes, 0, picture.bytes.size, options)?.asImageBitmap()
}

private val SAMPLE_TITLE = TextStyle(fontSize = 14.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp)
private val SAMPLE_DETAIL = TextStyle(fontSize = 9.sp, lineHeight = 10.sp, letterSpacing = 0.sp)
private val PICTURE_SAMPLE = 40.dp
private const val PICTURE_SAMPLE_PIXELS = 120
private const val MAX_SAMPLE_RATIO = 3f
private const val OPAQUE = -0x1000000
