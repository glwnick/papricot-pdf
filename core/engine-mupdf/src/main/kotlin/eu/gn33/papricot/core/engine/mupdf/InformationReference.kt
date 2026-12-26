// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Where the trailer of [document] refers to its information dictionary. MuPDF's journal follows objects, not the trailer, so
 * an undo would leave it referring to a dictionary that is gone, once a step gave the document one of its own. Only
 * the first such step does, as those after it change that dictionary. Called under the document lock.
 */
internal class InformationReference(private val document: PDFDocument) {
    /** The step, from 1, that made [made] stand in the trailer in place of [before]. */
    private class Change(val step: Int, val before: PDFObject, val made: Int)

    private var change: Change? = null
    private var before: PDFObject? = null

    /** Remembers what stands there now, before a step that may change it. */
    fun read() {
        before = document.trailer.using { it.get(INFO) }
    }

    /** What [read] remembered was before step [step], which is made. */
    fun stepped(step: Int) {
        // The steps from there on, which could have been made again, are no more.
        if (change?.let { it.step >= step } == true) change = null
        val old = checkNotNull(before)
        val now = document.trailer.using { trailer -> trailer.get(INFO).using { it.asIndirect() } }
        if (now != 0 && (!old.isIndirect || old.asIndirect() != now)) change = Change(step, old, now)
    }

    /** Puts there what belongs, once the document has the changes of the first [steps] steps, or a step was given up. */
    fun moved(steps: Int) {
        val made = change?.takeIf { steps >= it.step }?.made
        val wanted = if (made != null) document.newIndirect(made, 0) else change?.before ?: before ?: return
        document.trailer.using { trailer ->
            val stands = trailer.get(INFO).using { it.isIndirect == wanted.isIndirect && it.asIndirect() == wanted.asIndirect() }
            // One written into the trailer itself stands there until a step puts a reference in its place.
            if (!stands) if (wanted.isNull && !wanted.isIndirect) trailer.forget(INFO) else trailer.put(INFO, wanted)
        }
    }

    private companion object {
        const val INFO = "Info"
    }
}
