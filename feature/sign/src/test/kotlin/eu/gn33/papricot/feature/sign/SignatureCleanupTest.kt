// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/** Finding a signature in a picture (docs/adr/0057-signature-vault.md): paper, shadows and dust go, ink stays. */
class SignatureCleanupTest {
    @Test
    fun paperBecomesTransparentAndInkEvenAndThePictureIsCroppedToIt() {
        val found = checkNotNull(SignatureCleanup.signatureIn(photo()))

        // The line, with a pixel around it.
        assertThat(found.width).isIn(LINE.count() - 2..LINE.count() + 4)
        assertThat(found.height).isIn(PEN - 1..PEN + 4)
        val middle = found.argb[found.height / 2 * found.width + found.width / 2]
        assertThat(middle ushr 24).isEqualTo(255)
        assertThat(middle and 0xFF).isGreaterThan(middle shr 16 and 0xFF)
        assertThat(found.argb.map { it and 0xFFFFFF }.toSet()).hasSize(1)
    }

    @Test
    fun aShadowAcrossThePaperIsNotInk() {
        val plain = checkNotNull(SignatureCleanup.signatureIn(photo()))
        // From full light on the left to little more than half on the right, as under a lamp.
        val shaded = checkNotNull(SignatureCleanup.signatureIn(photo { x, _ -> 1f - 0.45f * x / WIDTH }))

        assertThat(shaded.height).isIn(plain.height - 2..plain.height + 2)
        assertThat(shaded.width).isIn(plain.width - 4..plain.width + 4)
    }

    @Test
    fun paperGrainAndDustAreLeftOut() {
        val random = Random(1)
        val grainy = photo { _, _ -> 1f - random.nextFloat() * 0.04f }
        // Dust far from the signature, which would stretch the crop.
        for ((x, y) in listOf(5 to 5, 590 to 290, 300 to 20)) grainy.argb[y * WIDTH + x] = OPAQUE

        val found = checkNotNull(SignatureCleanup.signatureIn(grainy))

        assertThat(found.width).isAtMost(LINE.count() + 6)
        assertThat(found.height).isAtMost(PEN + 6)
    }

    @Test
    fun theDotOfAnIStays() {
        val picture = photo()
        for (y in 80 until 86) for (x in 200 until 206) picture.argb[y * WIDTH + x] = INK

        assertThat(checkNotNull(SignatureCleanup.signatureIn(picture)).height).isAtLeast(TOP - 80)
    }

    @Test
    fun aFaintPencilIsFoundWhenLessBackgroundGoes() {
        val faint = Pixels(IntArray(WIDTH * HEIGHT) { if (onLine(it)) gray(205) else gray(240) }, WIDTH, HEIGHT)

        assertThat(SignatureCleanup.signatureIn(faint, strength = 1f)).isNull()
        assertThat(SignatureCleanup.signatureIn(faint, strength = 0f)).isNotNull()
    }

    @Test
    fun blankPaperHoldsNoSignature() {
        assertThat(SignatureCleanup.signatureIn(Pixels(IntArray(WIDTH * HEIGHT) { gray(236) }, WIDTH, HEIGHT))).isNull()
    }

    @Test
    fun aPictureWithATransparentBackgroundIsOnlyCropped() {
        val clear = Pixels(IntArray(WIDTH * HEIGHT) { if (onLine(it)) INK_LIGHT else 0 }, WIDTH, HEIGHT)

        val found = checkNotNull(SignatureCleanup.signatureIn(clear))

        assertThat(found.width to found.height).isEqualTo(LINE.count() + 2 to PEN + 2)
        assertThat(found.argb.toSet()).containsExactly(0, INK_LIGHT)
    }

    @Test
    fun aFullyTransparentPictureHoldsNoSignature() {
        assertThat(SignatureCleanup.signatureIn(Pixels(IntArray(100), 10, 10))).isNull()
    }

    @Test
    fun aPictureOfOnePixelIsHandled() {
        assertThat(SignatureCleanup.signatureIn(Pixels(intArrayOf(gray(200)), 1, 1))).isNull()
    }

    /** Cream paper with a dark blue line on it, each pixel as light as [light] says. */
    private fun photo(light: (Int, Int) -> Float = { _, _ -> 1f }) = Pixels(
        IntArray(WIDTH * HEIGHT) { index ->
            val color = if (onLine(index)) INK else PAPER
            val share = light(index % WIDTH, index / WIDTH)
            (0..2).fold(OPAQUE) { sum, channel -> sum or (((color shr channel * 8 and 0xFF) * share).toInt() shl channel * 8) }
        },
        WIDTH,
        HEIGHT,
    )

    private fun onLine(index: Int) = index % WIDTH in LINE && index / WIDTH in TOP until TOP + PEN

    private fun gray(level: Int) = OPAQUE or (level * 0x010101)

    private companion object {
        const val WIDTH = 600
        const val HEIGHT = 300
        const val TOP = 140
        const val PEN = 7
        val LINE = 100 until 500
        const val OPAQUE = -0x1000000
        const val INK = OPAQUE or 0x1B2A6B
        const val INK_LIGHT = OPAQUE or 0xE0E0E0
        const val PAPER = OPAQUE or 0xF4EFE2
    }
}
