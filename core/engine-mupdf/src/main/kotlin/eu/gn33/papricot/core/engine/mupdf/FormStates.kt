// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * What every field and widget of a form says, by object number, to find the ones its scripts changed
 * (docs/adr/0053-form-scripts.md): a script can set any field, and MuPDF does not say which it did. Each is its dictionary
 * as printed, without what it refers to, so comparing two readings finds a new value, state, color or flag.
 */
internal class FormStates private constructor(private val states: Map<Int, String>, private val parents: Map<Int, Int>) {
    /** The objects that say something else here than in [before]. */
    fun changedSince(before: FormStates): Set<Int> = states.keys.filterTo(HashSet()) { states[it] != before.states[it] }

    /** Whether [number], or a field it belongs to, is among [changed]: a widget shows the value of its field. */
    fun isIn(changed: Set<Int>, number: Int): Boolean = lineOf(number).any { it in changed }

    /** Whether [number], or a field it belongs to, has choices. */
    fun hasOptions(number: Int): Boolean = lineOf(number).any { OPTIONS in states[it].orEmpty() }

    private fun lineOf(number: Int): Sequence<Int> = generateSequence(number) { parents[it] }.take(MAX_DEPTH + 1)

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
            val states = HashMap<Int, String>()
            val parents = HashMap<Int, Int>()
            Walk { field, number, parent ->
                states[number] = field.resolve().using { it.toString(true, true) }
                if (parent != null) parents[number] = parent
                true
            }.fields(document)
            return FormStates(states, parents)
        }
    }
}
