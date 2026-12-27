// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.testing.engine.StressDocuments
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** Pages as a scanner makes them, for documents of a gigabyte: paper grain everywhere, which JPEG keeps poorly, so each is large. */
internal object GrainyScans {
    fun make(): StressDocuments.Scans {
        val random = Random(SEED)
        return StressDocuments.Scans(List(DISTINCT_IMAGES) { page(random) }, WIDTH, HEIGHT)
    }

    private fun page(random: Random): ByteArray {
        val pixels = IntArray(WIDTH * HEIGHT) {
            val grain = PAPER - random.nextInt(GRAIN)
            Color.rgb(grain, grain, grain - random.nextInt(GRAIN))
        }
        val bitmap = createBitmap(WIDTH, HEIGHT)
        try {
            bitmap.setPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    const val GIGABYTE = 1L shl 30
    private const val SEED = 26
    private const val DISTINCT_IMAGES = 4

    /** A4 at 200 dpi. */
    private const val WIDTH = 1654
    private const val HEIGHT = 2339
    private const val PAPER = 250
    private const val GRAIN = 40
    private const val JPEG_QUALITY = 90
}
