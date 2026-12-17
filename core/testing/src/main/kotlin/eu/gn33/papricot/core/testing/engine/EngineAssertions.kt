// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.model.Rect
import java.nio.Buffer
import kotlin.math.abs

/**
 * The pixel at ([x], [y]) as an ARGB color int, with premultiplied channels exactly as rendered.
 */
fun RenderedPixels.argbAt(x: Int, y: Int): Int {
    require(x in 0 until width && y in 0 until height) { "($x, $y) is outside $width x $height" }
    val buffer = pixels
    val index = y * rowBytes + x * 4
    fun channel(offset: Int): Int = buffer.get(index + offset).toInt() and 0xFF
    return (channel(3) shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
}

/** The pixels as tightly packed RGBA rows, without any row padding, for comparing renders byte by byte. */
fun RenderedPixels.bytes(): ByteArray {
    val buffer = pixels
    val rowLength = width * 4
    val result = ByteArray(rowLength * height)
    for (row in 0 until height) {
        val view = buffer.duplicate()
        // Through Buffer: ByteBuffer.position(int) only exists from API 34.
        val viewAsBuffer: Buffer = view
        viewAsBuffer.position(row * rowBytes)
        view.get(result, row * rowLength, rowLength)
    }
    return result
}

/** Throws [AssertionError] unless every channel of [actual] is within [tolerance] of [expected]. */
fun assertColorNear(actual: Int, expected: Int, tolerance: Int = 4, where: String = "") {
    val close = (0..24 step 8).all { shift -> abs((actual ushr shift and 0xFF) - (expected ushr shift and 0xFF)) <= tolerance }
    if (!close) {
        throw AssertionError(
            "Color ${hex(actual)} is not within $tolerance of ${hex(expected)}${if (where.isEmpty()) "" else " at $where"}"
        )
    }
}

private fun hex(color: Int): String = "#%08X".format(color)

/** Opens [source] and throws [AssertionError] unless it opened. */
suspend fun DocumentEngine.openOrFail(source: DocumentSource, password: DocumentPassword? = null): DocumentSession =
    when (val result = open(source, password)) {
        is OpenResult.Opened -> result.session
        else -> throw AssertionError("Expected ${source.name} to open, got $result")
    }

/**
 * Runs [block] and returns the [T] it throws; throws [AssertionError] if it throws nothing or something else.
 * Unlike JUnit's `assertThrows`, [block] may call suspending functions.
 */
// A reified type parameter cannot appear in a catch clause, so the type check happens inside it.
@Suppress("InstanceOfCheckForException")
inline fun <reified T : Throwable> assertThrowsSuspending(block: () -> Unit): T {
    try {
        block()
    } catch (expected: Throwable) {
        if (expected is T) return expected
        throw AssertionError("Expected ${T::class.java.simpleName}, got $expected", expected)
    }
    throw AssertionError("Expected ${T::class.java.simpleName}, but nothing was thrown")
}

/** Whether this area covers [other], give or take [tolerance] on each side. */
fun Rect.coversNear(other: Rect, tolerance: Float): Boolean = left <= other.left + tolerance && top <= other.top + tolerance &&
    right >= other.right - tolerance && bottom >= other.bottom - tolerance
