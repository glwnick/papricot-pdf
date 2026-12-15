// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf

/**
 * The layer that draws strokes while they are drawn, for what lies over the document to keep them off it (docs/adr/0040-ink.md):
 * the layer's view draws above the whole window, bars included, until a stroke is finished.
 */
val LocalInkLayer = staticCompositionLocalOf<InkLayer?> { null }

/** Keeps strokes being drawn off this layout, which lies over the document: a bar, a tool rail, the page scroller. */
fun Modifier.coversInk(): Modifier = this then CoversInk

private data object CoversInk : ModifierNodeElement<CoversInkNode>() {
    override fun create() = CoversInkNode()

    override fun update(node: CoversInkNode) = Unit
}

private class CoversInkNode : Modifier.Node(), GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var layer: InkLayer? = null

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val now = currentValueOf(LocalInkLayer)
        if (now !== layer) layer?.cover(this, null)
        layer = now
        now?.cover(this, coordinates.boundsInWindow())
    }

    override fun onDetach() {
        layer?.cover(this, null)
        layer = null
    }
}
