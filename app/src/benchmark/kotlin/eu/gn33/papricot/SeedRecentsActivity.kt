// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.graphics.createBitmap
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import eu.gn33.papricot.core.storage.RecentDocuments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * Benchmark build only (never in the release build): replaces the recent documents with [EXTRA_COUNT] made-up ones,
 * each with a thumbnail, so the startup benchmark can measure home with a full list (docs/adr/0017-recents.md).
 * Shows "Seeded N" when done. The documents do not exist; home lists them all the same.
 *
 * Seeding runs to its end even if Android destroys the screen meanwhile (it empties the list first, so stopping half
 * way would leave it empty), and a screen Android creates again from the task does not seed again.
 */
@AndroidEntryPoint
class SeedRecentsActivity : ComponentActivity() {
    @Inject
    lateinit var recents: RecentDocuments

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply { text = getString(R.string.benchmark_seeding) }
        setContentView(status)
        if (savedInstanceState != null) return
        val count = intent.getIntExtra(EXTRA_COUNT, 0).coerceIn(0, RecentDocuments.MAX_RECENTS)
        lifecycleScope.launch {
            withContext(Dispatchers.IO + NonCancellable) { seed(count) }
            status.text = getString(R.string.benchmark_seeded, count)
        }
    }

    private suspend fun seed(count: Int) {
        recents.clear()
        val thumbnail = thumbnail(recents.thumbnailSize)
        repeat(count) { index ->
            val uri = "content://eu.gn33.papricot.benchmark/recent/$index"
            recents.record(uri, "Benchmark document ${index + 1}.pdf")
            recents.storeThumbnail(uri, thumbnail)
        }
    }

    /** A page of grey lines, like text, as a JPEG of the app's thumbnail size. */
    private fun thumbnail(size: Int): ByteArray {
        val width = size * A4_WIDTH / A4_HEIGHT
        val bitmap = createBitmap(width, size)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val ink = Paint().apply { color = Color.GRAY }
        val margin = width / MARGIN_DIVISOR
        var y = margin
        while (y < size - margin) {
            canvas.drawRect(margin.toFloat(), y.toFloat(), (width - margin).toFloat(), (y + 2).toFloat(), ink)
            y += LINE_STEP
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray().also {
            bitmap.recycle()
        }
    }

    private companion object {
        const val EXTRA_COUNT = "count"
        const val A4_WIDTH = 595
        const val A4_HEIGHT = 842
        const val MARGIN_DIVISOR = 8
        const val LINE_STEP = 6
        const val JPEG_QUALITY = 85
    }
}
