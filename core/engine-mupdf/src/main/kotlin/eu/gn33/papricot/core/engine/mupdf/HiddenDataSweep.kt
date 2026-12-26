// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.mupdf.DanglingReferences.Companion.forEachReference

/**
 * Goes through every object of [document] a reader can come to, for the kinds of [HiddenData] that may be anywhere in it:
 * details, scripts, attachments, thumbnails and private data. It counts them, and takes out those of [removed].
 * Called under the document lock, inside a journal operation if it takes anything out.
 */
internal class HiddenDataSweep(private val document: PDFDocument, private val removed: Set<HiddenData> = emptySet()) {
    private val counts = IntArray(HiddenData.entries.size)

    /** Kinds the document has though nothing of them was counted, such as an empty list of files. */
    private val present = HashSet<HiddenData>()

    /** Whether content may be on a layer because of others, so that it can be hidden while no layer is. */
    var hasLayerRules = false
        private set

    /** How much there is, or was, of [kind]. */
    fun count(kind: HiddenData): Int = maxOf(counts[kind.ordinal], if (kind in present) 1 else 0)

    fun run() {
        val reached = ArrayList<Int>()
        val scripted = HashSet<Int>()
        val holders = LinkedHashSet<Int>()
        document.forEachReachable { number, text ->
            reached += number
            if (text.contains(SCRIPT)) scripted += number
            if (KEYS.any(text::contains)) holders += number
            hasLayerRules = hasLayerRules || text.contains("/OCMD")
        }
        // What starts a script need not say so itself: it may only refer to it.
        if (scripted.isNotEmpty()) {
            for (number in reached) forEachReference(document.textOf(number).orEmpty()) { if (it in scripted) holders += number }
        }
        for (number in holders) document.newIndirect(number, 0).using { sweep(it, 0) }
        sweepCatalog()
    }

    private fun sweep(value: PDFObject, depth: Int) {
        if (depth > MAX_DEPTH) return
        if (value.isDictionary) {
            takeKeys(value)
            takeScripts(value)
            value.forEachEntry { _, item -> if (!item.isIndirect) sweep(item, depth + 1) }
        } else if (value.isArray) {
            for (index in value.size() - 1 downTo 0) {
                value.get(index).using { item ->
                    if (isScript(item)) {
                        found(HiddenData.Scripts)
                        if (HiddenData.Scripts in removed) return@using value.delete(index)
                    }
                    if (!item.isIndirect) sweep(item, depth + 1)
                }
            }
        }
    }

    private fun takeKeys(holder: PDFObject) {
        if (holder.get(METADATA).using { it.isStream }) take(HiddenData.Details, holder, METADATA)
        if (holder.get("Type").using { it.isNamed("Page") }) take(HiddenData.Thumbnails, holder, "Thumb")
        // When private data was last changed goes with it.
        if (take(HiddenData.PrivateData, holder, "PieceInfo")) take(HiddenData.PrivateData, holder, "LastModified", counts = false)
        if (take(HiddenData.Attachments, holder, "EF")) take(HiddenData.Attachments, holder, "RF", counts = false)
        take(HiddenData.Attachments, holder, "AF", counts = false)
        take(HiddenData.Scripts, holder, "OnInstantiate")
        if (!isScript(holder) && holder.get("S").using { it.isName }) take(HiddenData.Scripts, holder, "JS")
    }

    /** Takes the scripts [holder] starts, leaving what one goes on to do that is none. */
    private fun takeScripts(holder: PDFObject) {
        val keys = holder.keyList()
        val started = keys.indices.filter { place -> holder.valueAt(place).using(::isScript) }
        repeat(started.size) { found(HiddenData.Scripts) }
        if (HiddenData.Scripts in removed && started.isNotEmpty()) {
            // Found before any is taken, as the places move then.
            val next = started.map { place -> holder.valueAt(place).using { nextOf(it, 0) } }
            for ((place, action) in started.zip(next)) {
                if (action == null) holder.delete(keys[place]) else action.using { holder.put(keys[place], it) }
            }
        }
        keys.forEach { it.destroy() }
    }

    private fun isScript(value: PDFObject) = value.isDictionary && value.get("S").using { it.isNamed("JavaScript") }

    /** The first action after the script [action] that is none itself, for the caller to let go; null if there is none. */
    private fun nextOf(action: PDFObject, depth: Int): PDFObject? = action.get("Next").using { next ->
        when {
            depth > MAX_DEPTH -> null
            next.isArray -> (0 until next.size()).firstNotNullOfOrNull { index -> next.get(index).using { itselfOrNext(it, depth) } }
            else -> itselfOrNext(next, depth)
        }
    }

    private fun itselfOrNext(action: PDFObject, depth: Int): PDFObject? = when {
        !action.isDictionary -> null
        isScript(action) -> nextOf(action, depth + 1)
        action.isIndirect -> document.newIndirect(action.asIndirect(), 0)
        else -> ObjectCopies.dictionaryOf(document, action)
    }

    /** What only the catalog has, the form it leads to, and the information dictionary. */
    private fun sweepCatalog() = document.withForm { catalog, form ->
        catalog.get("Names").using { names ->
            if (take(HiddenData.Scripts, names, "JavaScript", counts = false)) present += HiddenData.Scripts
            if (take(HiddenData.Attachments, names, "EmbeddedFiles", counts = false)) present += HiddenData.Attachments
            take(HiddenData.PrivateData, names, "IDS")
            take(HiddenData.PrivateData, names, "URLS")
            if (removed.isNotEmpty() && names.isDictionary && names.size() == 0) catalog.delete("Names")
        }
        take(HiddenData.Attachments, catalog, "Collection", counts = false)
        take(HiddenData.PrivateData, catalog, "SpiderInfo")
        take(HiddenData.Scripts, form, "CO", counts = false)
        if (XfaForms.hasScripts(document)) take(HiddenData.Scripts, form, "XFA")
        if (document.trailer.using { trailer -> trailer.get(INFO).using { it.isDictionary && it.size() > 0 } }) {
            found(HiddenData.Details)
            if (HiddenData.Details in removed) DocumentDetails.clear(document)
        }
    }

    /** Counts what [holder] has for [key], if anything, as of [kind], and takes it out if that goes; returns whether it had. */
    private fun take(kind: HiddenData, holder: PDFObject, key: String, counts: Boolean = true): Boolean {
        if (!holder.isDictionary || holder.get(key).using { it.isNull }) return false
        if (counts) found(kind)
        if (kind in removed) holder.delete(key)
        return true
    }

    private fun found(kind: HiddenData) {
        counts[kind.ordinal]++
    }

    private companion object {
        const val INFO = "Info"
        const val METADATA = "Metadata"
        const val SCRIPT = "/S/JavaScript"
        val KEYS = listOf(SCRIPT, "/Metadata", "/Thumb", "/PieceInfo", "/EF", "/AF", "/OnInstantiate", "/JS")

        /** Deeper than anything a document writes in place, or than one script starts the next. */
        const val MAX_DEPTH = 32
    }
}
