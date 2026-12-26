// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.mupdf.DanglingReferences.Companion.forEachReference

/**
 * The layers of [document], of [pageCount] pages that [pageAt] loads, a reader does not see, and what lies on them.
 * `hidden_layers.c` says what is hidden, as MuPDF draws it, and writes a page's content again without it.
 * Called under the document lock.
 */
internal class HiddenLayers(
    private val document: PDFDocument,
    private val pageCount: Int,
    private val pageAt: (Int) -> PDFPage,
) {
    /** How many layers the document lists. */
    private val listed: Int = withList { if (it.isArray) it.size() else 0 }

    /** The hidden layers, by object number. */
    private val hidden: Set<Int> = if (listed == 0) emptySet() else hiddenAsked(pageAt(0))

    private fun hiddenAsked(page: PDFPage): Set<Int> = withList { list ->
        (0 until listed).filter { ask(page, IS_LAYER_HIDDEN, it) }
            .mapNotNullTo(HashSet()) { place -> list.get(place).using { if (it.isIndirect) it.asIndirect() else null } }
    }

    private inline fun <T> withList(crossinline block: (PDFObject) -> T): T =
        document.withForm { catalog, _ -> catalog.get(PROPERTIES).using { it.get(LAYERS).using(block) } }

    /**
     * How many layers are hidden. One without a name, as [remove] leaves those it has to keep, counts only if it hides
     * something. So does a layer that shows only without another ([hasRules]), as content can be hidden while no layer is.
     */
    fun count(hasRules: Boolean): Int {
        val named = hidden.count { number -> document.newIndirect(number, 0).using { it.get("Name").using(::isWritten) } }
        val mayHide = hidden.isNotEmpty() || listed > 0 && hasRules
        return if (named == 0 && mayHide && (0 until pageCount).any { ask(pageAt(it), HAS_HIDDEN) }) 1 else named
    }

    private fun isWritten(name: PDFObject) = name.isString && name.asByteString().isNotEmpty()

    /** Takes what is hidden out, and the hidden layers, inside a journal operation; returns the pages that had any, by their place. */
    fun remove(): List<Int> {
        if (listed == 0) return emptyList()
        val hiding = (0 until pageCount).filter { ask(pageAt(it), HAS_HIDDEN) }
        val shared = hiding.flatMapTo(HashSet()) { resourcesOf(it).shared }
        val sharing = if (shared.isEmpty()) {
            hiding
        } else {
            (0 until pageCount).filter { it in hiding || resourcesOf(it).shared.any(shared::contains) }
        }
        // Read before the first page gets resources of its own.
        val inherited = sharing.mapNotNullTo(HashSet()) { resourcesOf(it).holder }
        val annotated = HiddenAnnotations(document, pageCount).remove { page, place, annotation ->
            !annotation.get("OC").using { it.isNull } && ask(pageAt(page), IS_ANNOTATION_HIDDEN, place)
        }
        for (page in sharing) ask(pageAt(page), REMOVE_HIDDEN)
        // Every page below has its own now, which hold what is left.
        for (number in inherited) document.newIndirect(number, 0).using { it.forget(RESOURCES) }
        removeLayers()
        return (hiding + annotated).distinct().sorted()
    }

    private fun ask(page: PDFPage, what: Int, which: Int = 0): Boolean = page.applyRedactions(false, HIDDEN_LAYERS, what, which)

    /**
     * Where a page's resources are: [shared], the objects other pages may have theirs in too, by number, and among them
     * the [holder], the one above the page that it inherits them from, if it does.
     */
    private class Resources(val shared: Set<Int>, val holder: Int?)

    private fun resourcesOf(page: Int): Resources {
        val shared = HashSet<Int>()
        var holder: Int? = null
        var node = document.findPage(page)
        var depth = 0
        while (node.isDictionary && depth < MAX_DEPTH) {
            val found = node.get(RESOURCES).using { resources ->
                if (resources.isIndirect) shared += resources.asIndirect()
                resources.get("XObject").using { if (it.isIndirect) shared += it.asIndirect() }
                resources.isDictionary
            }
            if (found) {
                if (depth > 0 && node.isIndirect) holder = node.asIndirect().also(shared::add)
                break
            }
            node = node.using { it.get("Parent") }
            depth++
        }
        node.destroy()
        return Resources(shared, holder)
    }

    /**
     * Takes the hidden layers off the document's list. One that something shown still asks about, as what shows only while
     * that layer is off, has to stay hidden, so it only loses its name.
     */
    private fun removeLayers() = document.withForm { catalog, _ ->
        catalog.get(PROPERTIES).using { properties ->
            catalog.delete(PROPERTIES)
            val asked = HashSet<Int>()
            document.forEachReachable { _, text -> forEachReference(text) { if (it in hidden) asked += it } }
            properties.forget("Configs")
            prune(properties, hidden - asked, 0)
            if (properties.get(LAYERS).using { it.size() } == 0) return@using
            properties.get("D").using { shown ->
                shown.forget("Name")
                shown.forget("Creator")
                for (number in asked) document.newIndirect(number, 0).using { keepNameless(it, shown) }
            }
            catalog.put(PROPERTIES, properties)
        }
    }

    private fun keepNameless(layer: PDFObject, shown: PDFObject) {
        document.newString("").using { layer.put("Name", it) }
        layer.get("Usage").using { if (it.isDictionary) it.forget("CreatorInfo") }
        shown.get("OFF").using { off ->
            when {
                !off.isArray -> document.newArray().using { list ->
                    list.append(layer)
                    shown.put("OFF", list)
                }
                (0 until off.size()).none { place -> off.get(place).using { it.isIndirect && it.asIndirect() == layer.asIndirect() } } ->
                    off.append(layer)
            }
        }
    }

    /** Takes the objects numbered [gone] out of every list below [value], but not out of the layers themselves. */
    private fun prune(value: PDFObject, gone: Set<Int>, depth: Int) {
        if (depth > MAX_DEPTH || gone.isEmpty()) return
        if (value.isArray) {
            for (place in value.size() - 1 downTo 0) {
                val goes = value.get(place).using { item ->
                    (item.isIndirect && item.asIndirect() in gone).also { if (!it) prune(item, gone, depth + 1) }
                }
                if (goes) value.delete(place)
            }
        } else if (value.isDictionary && value.get("Type").using { !it.isNamed("OCG") && !it.isNamed("OCMD") }) {
            value.forEachEntry { _, item -> prune(item, gone, depth + 1) }
        }
    }

    private companion object {
        const val PROPERTIES = "OCProperties"
        const val LAYERS = "OCGs"
        const val RESOURCES = "Resources"
        const val MAX_DEPTH = 32

        // What hidden_layers.c takes in place of a way to redact.
        const val HIDDEN_LAYERS = -2
        const val IS_LAYER_HIDDEN = 0
        const val IS_ANNOTATION_HIDDEN = 1
        const val HAS_HIDDEN = 2
        const val REMOVE_HIDDEN = 3
    }
}
