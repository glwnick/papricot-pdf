// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * What every field and widget of a form says, by object number, to find the ones its scripts changed
 * (docs/adr/0053-form-scripts.md): a script can set any field, and MuPDF does not say which it did. Each is its dictionary
 * as printed, without what it refers to, so comparing two readings finds a new value, state, color or flag.
 *
 * Reading thousands of fields takes tens of milliseconds, so a reading is kept from one fill to the next
 * (docs/adr/0056-form-performance.md): [readAgain] goes straight to the objects, without walking the tree again.
 */
internal class FormStates private constructor(private val tree: Tree, private val texts: Array<String>) {
    /** The objects of [tree] that say something else here than in [before], a reading of the same tree. */
    fun changedSince(before: FormStates): Set<Int> {
        check(tree === before.tree) { "Readings of different forms" }
        return tree.numbers.indices.filter { texts[it] != before.texts[it] }.mapTo(HashSet()) { tree.numbers[it] }
    }

    /** The objects [changed] and all below them: a widget shows the value of its field. */
    fun below(changed: Set<Int>): Set<Int> {
        val found = HashSet<Int>()
        val pending = ArrayDeque(changed)
        while (pending.isNotEmpty()) {
            val number = pending.removeFirst()
            if (found.add(number)) pending += tree.children[number].orEmpty()
        }
        return found
    }

    /** Whether [number], or a field it belongs to, has choices. */
    fun hasOptions(number: Int): Boolean = generateSequence(number) { tree.parents[it] }.take(MAX_DEPTH + 1)
        .any { line -> tree.places[line]?.let { OPTIONS in texts[it] } == true }

    /** The same fields and widgets as they are now; only [numbers] of them are read, if given, the others being as they were. */
    fun readAgain(document: PDFDocument, numbers: Set<Int>? = null): FormStates {
        val now = texts.copyOf()
        val places = numbers?.mapNotNull(tree.places::get) ?: tree.numbers.indices
        for (place in places) now[place] = textOf(document, tree.numbers[place])
        return FormStates(tree, now)
    }

    /** The fields and widgets of a form, in the order found, and which belongs to which. */
    private class Tree(val numbers: List<Int>, val parents: Map<Int, Int>) {
        /** Where each number is in [numbers]. */
        val places: Map<Int, Int> = numbers.withIndex().associate { (place, number) -> number to place }
        val children: Map<Int, List<Int>> = parents.keys.groupBy(parents::getValue)
    }

    /**
     * Goes through the tree, each object once, so a hostile one neither loops nor takes long, as [FormFields] does, until
     * [visit] returns false for one.
     */
    private class Walk(private val visit: (field: PDFObject, number: Int, parent: Int?) -> Boolean) {
        private val seen = HashSet<Int>()
        private var stopped = false

        fun fields(document: PDFDocument) = try {
            val fields = document.trailer.using { trailer ->
                trailer.get("Root").using { root -> root.get("AcroForm").using { it.get("Fields") } }
            }
            fields.using { go(it, parent = null, depth = 0) }
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") damaged: RuntimeException) {
            // MuPDF reports a broken object as a RuntimeException; the fields before it still count.
        }

        private fun go(fields: PDFObject, parent: Int?, depth: Int) {
            if (depth > MAX_DEPTH || !fields.isArray) return
            for (index in 0 until fields.size()) {
                if (stopped || seen.size >= MAX_FIELDS) return
                fields.get(index).using { field ->
                    if (field.isIndirect && field.isDictionary && seen.add(field.asIndirect())) go(field, field.asIndirect(), parent, depth)
                }
            }
        }

        private fun go(field: PDFObject, number: Int, parent: Int?, depth: Int) {
            if (visit(field, number, parent)) field.get("Kids").using { go(it, number, depth + 1) } else stopped = true
        }
    }

    companion object {
        private const val MAX_DEPTH = 32
        private const val MAX_FIELDS = 100_000
        private const val ACTIONS = "AA"
        private const val OPTIONS = "/Opt"
        private const val CALCULATED = "CO"

        /** Whether any field of [document]'s form has actions, which its scripts are among. */
        fun hasActions(document: PDFDocument): Boolean {
            var found = false
            Walk { field, _, _ ->
                found = field.get(ACTIONS).using { it.isDictionary }
                !found
            }.fields(document)
            return found
        }

        /** The fields and widgets of [document]'s form as they are now, up to where an object cannot be read. */
        fun read(document: PDFDocument): FormStates {
            val texts = ArrayList<String>()
            val numbers = ArrayList<Int>()
            val parents = HashMap<Int, Int>()
            Walk { field, number, parent ->
                texts += field.resolve().using { it.toString(true, true) }
                numbers += number
                if (parent != null) parents[number] = parent
                true
            }.fields(document)
            return FormStates(Tree(numbers, parents), texts.toTypedArray())
        }

        /** Object [number] as printed; empty if it cannot be read. */
        private fun textOf(document: PDFDocument, number: Int): String = try {
            document.newIndirect(number, 0).using { reference -> reference.resolve().using { it.toString(true, true) } }
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            ""
        }

        /** Whether filling in the field of [widget] may run scripts that set other fields: its own, or the form's calculations. */
        fun mayChange(document: PDFDocument, widget: Int): Boolean =
            document.withForm { _, form -> form.get(CALCULATED).using { it.isArray && it.size() > 0 } } ||
                document.newIndirect(widget, 0).using { field -> field.getInheritable(ACTIONS).using { it.isDictionary && it.size() > 0 } }
    }
}
