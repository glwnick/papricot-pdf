// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp

/**
 * Buttons that show a [focusRing] are at least this tall, as tall as their touch target, so that the ring follows the button
 * and not the room Material adds around it for touch.
 */
val FocusRingMinHeight = 48.dp

/**
 * Marks the element with a 2 dp ring in [color], 2 dp outside its [shape], while it has the keyboard's focus
 * (`docs/design.md` section 9). Material's own mark, a faint tint, differs from the unfocused button by little more than
 * 1:1 in contrast. Put it before the element's own focus target, such as a Material button's modifier.
 */
fun Modifier.focusRing(shape: Shape, color: Color): Modifier = this then FocusRingElement(shape, color)

private data class FocusRingElement(val shape: Shape, val color: Color) : ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(shape, color)

    override fun update(node: FocusRingNode) {
        node.shape = shape
        node.color = color
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusRing"
        properties["shape"] = shape
        properties["color"] = color
    }
}

private class FocusRingNode(var shape: Shape, var color: Color) :
    Modifier.Node(),
    DrawModifierNode,
    FocusEventModifierNode {
    private var isFocused = false

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused == isFocused) return
        isFocused = focusState.isFocused
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!isFocused) return
        val width = RING_WIDTH.toPx()
        val inset = GAP.toPx() + width / 2
        val outline = shape.createOutline(Size(size.width + 2 * inset, size.height + 2 * inset), layoutDirection, this)
        translate(-inset, -inset) { drawOutline(outline, color, style = Stroke(width)) }
    }

    private companion object {
        val RING_WIDTH = 2.dp
        val GAP = 2.dp
    }
}
