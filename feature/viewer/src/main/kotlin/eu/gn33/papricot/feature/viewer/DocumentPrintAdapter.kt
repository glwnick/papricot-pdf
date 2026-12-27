// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.util.Log
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Prints [document] from Android's print dialog (docs/adr/0028-print.md), once the reader said whether its annotations, if it
 * has any, are printed too; null on a device that cannot print, whose menu has no "Print…". Needs an activity's context, as
 * Android's print dialog does.
 */
@Composable
internal fun rememberPrint(document: ShownDocument): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isAsking by rememberSaveable(document) { mutableStateOf(false) }
    val prints = document.contents.prints
    if (isAsking) {
        PrintAnnotationsDialog(dismiss = { isAsking = false }) { annotations ->
            isAsking = false
            context.print(prints.job(annotations))
        }
    }
    return remember(context, document) {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_PRINTING)) {
            { val _ = scope.launch { if (prints.hasAnnotations()) isAsking = true else context.print(prints.job()) } }
        } else {
            null
        }
    }
}

/** Asks whether the annotations are printed too, and [print]s with them or without. */
@Composable
internal fun PrintAnnotationsDialog(dismiss: () -> Unit, print: (annotations: Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.viewer_print_annotations_title)) },
        text = { Text(stringResource(R.string.viewer_print_annotations_text)) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = dismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = { print(false) }) { Text(stringResource(R.string.viewer_print_without)) }
                PlainButton(onClick = { print(true) }) { Text(stringResource(R.string.viewer_print_with)) }
            }
        },
    )
}

private fun Context.print(print: DocumentPrint) {
    val manager = getSystemService(PrintManager::class.java) ?: return
    val _ = manager.print(print.name, DocumentPrintAdapter(print, this), null)
}

/**
 * Gives Android's print dialog the PDF of [print] it asks for: the page count at once, the pages off the main thread,
 * stopped when the dialog cancels them; failures are told in [context]'s words, which the dialog shows.
 */
internal class DocumentPrintAdapter(private val print: DocumentPrint, private val context: Context) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var attributes: PrintAttributes? = null

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal.isCanceled) {
            callback.onLayoutCancelled()
            return
        }
        attributes = newAttributes
        val info = PrintDocumentInfo.Builder(print.name)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(print.pageCount)
            .build()
        // Rendered pages depend on the paper and the resolution; a whole file does not.
        val changed = print.dependsOnPaper &&
            (oldAttributes?.mediaSize != newAttributes.mediaSize || oldAttributes?.resolution != newAttributes.resolution)
        callback.onLayoutFinished(info, changed)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal,
        callback: WriteResultCallback,
    ) {
        val media = attributes?.mediaSize
        val paper = media?.let { PrintPaper(it.widthMils, it.heightMils) }
        val dpi = attributes?.resolution?.horizontalDpi
        val ranges = pages.map { it.start..it.end }
        val job = scope.launch {
            try {
                val written = withContext(Dispatchers.IO) {
                    // The print framework closes the descriptor once the write is done.
                    val out = BufferedOutputStream(FileOutputStream(destination.fileDescriptor), BUFFER_BYTES)
                    print.write(ranges, paper, dpi, out).also { out.flush() }
                }
                callback.onWriteFinished(written.map { PageRange(it.first, it.last) }.toTypedArray())
            } catch (e: PrintFailure) {
                callback.onWriteFailed(message(e))
            } catch (e: CancellationException) {
                callback.onWriteCancelled()
                throw e
            } catch (expected: IOException) {
                // The print dialog stopped reading; it knows why.
                callback.onWriteFailed(null)
            } catch (e: IllegalStateException) {
                // A page could not be encoded, or a mistake of this app's own: the dialog says printing failed.
                Log.e(TAG, "Printing failed", e)
                callback.onWriteFailed(null)
            }
        }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    override fun onFinish() {
        scope.cancel()
        print.close()
    }

    private fun message(failure: PrintFailure): String = when (failure) {
        is PrintFailure.PageDamaged -> context.getString(R.string.viewer_print_page_damaged, failure.number)
        is PrintFailure.EngineStopped -> context.getString(R.string.viewer_print_engine_stopped)
        is PrintFailure.AnnotationsKept -> context.getString(R.string.viewer_print_annotations_kept)
        is PrintFailure.Unreadable -> context.getString(R.string.viewer_print_unreadable)
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val TAG = "PapricotPrint"
    }
}

/** Encodes strips of rendered pages as JPEG images of [QUALITY] for printing (docs/adr/0028-print.md). */
internal object JpegStripEncoder : StripEncoder {
    private const val QUALITY = 90

    override fun encode(pixels: RenderedPixels): ByteArray {
        val bitmap = createBitmap(pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
        try {
            check(bitmap.rowBytes == pixels.rowBytes) { "Row size ${pixels.rowBytes} does not match the bitmap's ${bitmap.rowBytes}" }
            bitmap.copyPixelsFromBuffer(BitmapPageImageFactory.readable(pixels.pixels))
            val jpeg = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, jpeg)) { "The page could not be encoded" }
            return jpeg.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
