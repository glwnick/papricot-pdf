// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.TonalButton
import eu.gn33.papricot.feature.viewer.canvas.CameraAnchor
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode
import eu.gn33.papricot.feature.viewer.canvas.PageView
import eu.gn33.papricot.feature.viewer.canvas.pageName
import eu.gn33.papricot.core.ui.R as UiR

/** The places the reader left by following links, so they can go back to them one by one, as in a browser (ADR 0021). */
@Stable
internal class WayBack(places: List<Place> = emptyList()) {
    /** Where the reader was: on [page], with the view [anchor] of the layout [mode]. */
    data class Place(val page: Int, val anchor: CameraAnchor, val mode: LayoutMode) {
        val view: PageView get() = PageView.Exactly(anchor, mode)
    }

    private var places by mutableStateOf(places)

    /** Where going back leads; null if there is nowhere to go back to. */
    val last: Place? get() = places.lastOrNull()

    fun leave(canvas: DocumentCanvasState) {
        val mode = canvas.layout?.mode ?: return
        places = (places + Place(canvas.currentPage, canvas.anchor(), mode)).takeLast(MAX_PLACES)
    }

    /** The pages moved: the places go with theirs, and those on pages that are gone are forgotten. */
    fun pagesMoved(pages: MovedPages) {
        places = places.mapNotNull { place ->
            val page = pages.of(place.page)
            val top = pages.of(place.anchor.page)
            if (page == null || top == null) null else place.copy(page = page, anchor = place.anchor.copy(page = top))
        }
    }

    /** Forgets the last place, as the reader is back there. */
    fun arrive() {
        places = places.dropLast(1)
    }

    companion object {
        /** Nobody remembers more. */
        const val MAX_PLACES = 20

        val Saver: Saver<WayBack, List<Any>> = Saver(
            save = { way -> way.places.flatMap { listOf(it.page, LayoutWords.write(it.mode)) + it.anchor.saved() } },
            restore = { saved ->
                WayBack(
                    saved.chunked(2 + CameraAnchor.SAVED_SIZE) {
                        Place(it[0] as Int, CameraAnchor.restored(it.drop(2)), LayoutWords.read(it[1] as String))
                    },
                )
            },
        )
    }
}

@Composable
internal fun rememberWayBack(document: ShownDocument): WayBack =
    rememberSaveable(document, saver = WayBack.Saver.whilePagesStay(document)) { WayBack() }

/**
 * Takes the reader back to where they followed a link: the system's back, and a button at the bottom that says where that
 * is, shown right after the jump and, once they moved on from there, with the bars ([barsShown]).
 */
@Composable
internal fun BoxScope.BackToPlace(
    way: WayBack,
    canvas: DocumentCanvasState,
    barsShown: Boolean,
    labels: PageLabels,
    cover: Dp,
    goTo: (page: Int, view: PageView) -> Unit,
) {
    val goBack: () -> Unit = {
        way.last?.let { place ->
            way.arrive()
            goTo(place.page, place.view)
        }
    }
    BackHandler(enabled = way.last != null) { goBack() }
    // Keeps saying where it led while it fades out.
    val shownPlace = remember(way) { arrayOfNulls<WayBack.Place>(1) }
    way.last?.let { shownPlace[0] = it }
    AnimatedVisibility(
        visible = way.last != null && (barsShown || canvas.isWhereReaderWent),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(bottom = cover)
            .padding(16.dp),
        enter = fadeIn(tween(FADE_MS)),
        exit = fadeOut(tween(FADE_MS)),
    ) {
        val place = shownPlace[0] ?: return@AnimatedVisibility
        TonalButton(
            onClick = { goBack() },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            BitmapIcon(UiR.drawable.ic_arrow_back_24, contentDescription = null)
            Text(
                stringResource(R.string.viewer_back_to_page, pageName(place.page, labels)),
                Modifier.padding(start = ButtonDefaults.IconSpacing)
            )
        }
    }
}

/** Short duration from docs/design.md section 6. */
private const val FADE_MS = 150
