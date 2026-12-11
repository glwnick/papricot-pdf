// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A print service with one printer, [PRINTER_NAME], which keeps the PDF of every job it gets for the test to read
 * ([awaitDocument]) instead of printing it. It runs in the test's own process.
 */
class TestPrintService : PrintService() {
    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession = Discovery()

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        val _ = printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val _ = printJob.start()
        val data = checkNotNull(printJob.document.data) { "The job has no document" }
        received.put(ParcelFileDescriptor.AutoCloseInputStream(data).use { it.readBytes() })
        val _ = printJob.complete()
    }

    private inner class Discovery : PrinterDiscoverySession() {
        override fun onStartPrinterDiscovery(priorityList: List<PrinterId>) = addPrinters(listOf(printer()))

        override fun onStopPrinterDiscovery() = Unit

        override fun onValidatePrinters(printerIds: List<PrinterId>) = Unit

        // The print dialog asks for the printer's capabilities once it is chosen.
        override fun onStartPrinterStateTracking(printerId: PrinterId) = addPrinters(listOf(printer()))

        override fun onStopPrinterStateTracking(printerId: PrinterId) = Unit

        override fun onDestroy() = Unit
    }

    private fun printer(): PrinterInfo {
        val id = generatePrinterId(PRINTER_ID)
        val capabilities = PrinterCapabilitiesInfo.Builder(id)
            .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, true)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A4, false)
            .addResolution(PrintAttributes.Resolution(RESOLUTION_ID, RESOLUTION_LABEL, DPI, DPI), true)
            .setColorModes(PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME, PrintAttributes.COLOR_MODE_COLOR)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        return PrinterInfo.Builder(id, PRINTER_NAME, PrinterInfo.STATUS_IDLE).setCapabilities(capabilities).build()
    }

    companion object {
        const val PRINTER_NAME: String = "Papricot test printer"
        private const val PRINTER_ID = "papricot-test-printer"
        private const val RESOLUTION_ID = "300"
        private const val RESOLUTION_LABEL = "300 dpi"
        private const val DPI = 300

        private val received = LinkedBlockingQueue<ByteArray>()

        /** Forgets documents received before. */
        fun clear() = received.clear()

        /** The PDF of the next job, waiting up to [timeoutMs]. */
        fun awaitDocument(timeoutMs: Long): ByteArray =
            checkNotNull(received.poll(timeoutMs, TimeUnit.MILLISECONDS)) { "No print job arrived" }
    }
}
