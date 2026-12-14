// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.device

import android.app.Instrumentation
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assertColorNear
import java.io.File

/**
 * A copy of `smoke.pdf` in the shared Downloads folder, where the system picker and the Files app list it, the way a
 * user's own downloaded files are. [delete] removes it again. Works from tests inside the app and from tests that drive
 * it from outside (`:e2e`).
 */
class DownloadsTestFile(private val instrumentation: Instrumentation, asset: String = SmokeDocument.ASSET) {
    val name = "papricot-e2e-${System.currentTimeMillis()}.pdf"
    private val delete: () -> Unit
    private var mediaStoreUri: Uri? = null

    init {
        val bytes = instrumentation.context.assets.open(asset).use { it.readBytes() }
        delete = addToMediaStoreDownloads(bytes) ?: copyToDownloadsWithShell(bytes)
    }

    fun delete() = delete.invoke()

    /** What the file holds now, as the app may have written it. */
    fun bytes(): ByteArray {
        val uri = mediaStoreUri
        if (uri != null) {
            return checkNotNull(instrumentation.targetContext.contentResolver.openInputStream(uri)).use { it.readBytes() }
        }
        return ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $SHARED_DOWNLOADS/$name"))
            .use { it.readBytes() }
    }

    /** Android 10 and later; null before. */
    private fun addToMediaStoreDownloads(bytes: ByteArray): (() -> Unit)? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = instrumentation.targetContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
        }
        val uri: Uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        resolver.openOutputStream(uri).use { checkNotNull(it).write(bytes) }
        mediaStoreUri = uri
        return { resolver.delete(uri, null, null) }
    }

    /** Android 9 has no MediaStore.Downloads; the shell user may write to the shared Download folder. */
    private fun copyToDownloadsWithShell(bytes: ByteArray): () -> Unit {
        val staging = File(checkNotNull(instrumentation.targetContext.externalCacheDir), name).apply { writeBytes(bytes) }
        // The shared storage of the device owner, as the shell sees it.
        val target = "$SHARED_DOWNLOADS/$name"
        shell("cp ${staging.absolutePath} $target")
        // The media scanner makes the file known to the Downloads provider, which the Files app lists.
        shell("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$target")
        staging.delete()
        return { shell("rm -f $target") }
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            // Reading the output to its end waits for the command to finish.
            val _ = it.readBytes()
        }
    }

    companion object {
        private const val WHITE = -0x1
        private const val SHARED_DOWNLOADS = "/storage/emulated/0/Download"

        /**
         * Checks that an image of page 1 of `smoke.pdf` as shown on screen, [width] by [height] pixels read through
         * [argbAt], has the green box and white paper where the document has them.
         */
        fun assertLooksLikeSmokePage(width: Int, height: Int, argbAt: (x: Int, y: Int) -> Int) {
            fun at(x: Float, y: Float): Int =
                argbAt((x / SmokeDocument.PAGE_WIDTH * width).toInt(), (y / SmokeDocument.PAGE_HEIGHT * height).toInt())
            // Center of the green box, and white paper well below it.
            assertColorNear(at(297.5f, 242f), SmokeDocument.GREEN, tolerance = 6, where = "green box")
            assertColorNear(at(297.5f, 600f), WHITE, tolerance = 6, where = "paper")
        }

        /** [assertLooksLikeSmokePage] for the part of a screenshot at [bounds]. */
        fun assertLooksLikeSmokePage(screenshot: Bitmap, bounds: Rect) =
            assertLooksLikeSmokePage(bounds.width(), bounds.height()) { x, y -> screenshot.getPixel(bounds.left + x, bounds.top + y) }
    }
}
