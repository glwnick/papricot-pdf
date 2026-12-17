// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

class InkErasingTest {
    private val line = listOf(Point(0f, 0f), Point(100f, 0f))

    @Test
    fun anEraserAcrossALineSplitsItWhereItsReachEnds() {
        val pieces = InkErasing.erased(listOf(line), path = listOf(Point(50f, -20f), Point(50f, 20f)), radius = 5f)
        assertThat(pieces).hasSize(2)
        val (left, right) = pieces
        assertThat(left.first()).isEqualTo(Point(0f, 0f))
        assertNear(left.last().x, 45f)
        assertNear(right.first().x, 55f)
        assertThat(right.last()).isEqualTo(Point(100f, 0f))
    }

    @Test
    fun aLineTheEraserMissesStaysAsItWas() {
        val lines = listOf(line, listOf(Point(0f, 50f), Point(100f, 50f)))
        val erased = InkErasing.erased(lines, path = listOf(Point(0f, 30f), Point(100f, 30f)), radius = 5f)
        assertThat(erased).isSameInstanceAs(lines)
        assertThat(InkErasing.touches(lines, listOf(Point(0f, 30f), Point(100f, 30f)), 5f)).isFalse()
        assertThat(InkErasing.touches(lines, listOf(Point(0f, 46f)), 5f)).isTrue()
    }

    @Test
    fun theEndsOfALineAndAWholeLineCanGo() {
        val end = InkErasing.erased(listOf(line), path = listOf(Point(100f, 0f)), radius = 10f).single()
        assertThat(end.first()).isEqualTo(Point(0f, 0f))
        assertNear(end.last().x, 90f)
        val start = InkErasing.erased(listOf(line), path = listOf(Point(0f, 0f)), radius = 10f).single()
        assertNear(start.first().x, 10f)
        assertThat(start.last()).isEqualTo(Point(100f, 0f))
        assertThat(InkErasing.erased(listOf(line), path = listOf(Point(0f, 0f), Point(100f, 0f)), radius = 1f)).isEmpty()
        // Only another line is left.
        val dot = listOf(Point(200f, 200f))
        assertThat(InkErasing.erased(listOf(line, dot), path = listOf(Point(0f, 0f), Point(100f, 0f)), radius = 1f))
            .containsExactly(dot)
        assertThat(InkErasing.erased(listOf(dot), path = listOf(Point(201f, 200f)), radius = 2f)).isEmpty()
    }

    @Test
    fun theCornersOfALineBetweenItsCutsAreKept() {
        val zigzag = listOf(Point(0f, 0f), Point(10f, 10f), Point(20f, 0f), Point(30f, 10f), Point(40f, 0f))
        val pieces = InkErasing.erased(listOf(zigzag), path = listOf(Point(0f, 0f)), radius = 2f)
        assertThat(pieces.single().drop(1)).containsExactly(Point(10f, 10f), Point(20f, 0f), Point(30f, 10f), Point(40f, 0f))
            .inOrder()
    }

    @Test
    fun aLineCrossedTwiceFallsIntoThreePieces() {
        val path = listOf(Point(20f, -10f), Point(20f, 10f), Point(80f, 10f), Point(80f, -10f))
        assertThat(InkErasing.erased(listOf(line), path, radius = 2f)).hasSize(3)
    }

    private fun assertNear(actual: Float, expected: Float) {
        assertThat(abs(actual - expected)).isLessThan(0.01f)
    }
}
