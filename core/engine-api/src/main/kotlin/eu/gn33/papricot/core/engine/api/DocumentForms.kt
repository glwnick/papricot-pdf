// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex

/**
 * How a [DocumentSession] reads the form of a document (docs/adr/0049-forms-in-the-engine.md), with the errors and
 * threading of [DocumentSession]. Fields are filled through [DocumentEditing.edit] ([DocumentEdit.FillField],
 * [DocumentEdit.ChooseOptions], [DocumentEdit.ToggleField]), as one step each. Documents other than PDF have no forms.
 */
interface DocumentForms {
    /**
     * The widgets of form fields on [page] that a reader sees, each with its field's current state, in the order a reader
     * goes through them with Tab (docs/adr/0052-field-navigation.md): the one the page asks for, else by rows. At most
     * [MAX_WIDGETS], the first the page lists. Hidden widgets, and those of a size that cannot be touched, are left out.
     */
    suspend fun formWidgets(page: PageIndex): List<FormWidget>

    /**
     * How many fields the form requires that still have no value (docs/adr/0054-reset-flatten-xfa.md): of those a reader
     * sees and can fill in, each counted once however many places show it.
     */
    suspend fun countMissingFields(): Int

    companion object {
        /** Most widgets one [formWidgets] call returns; a real page has far fewer. */
        const val MAX_WIDGETS: Int = 10_000
    }
}
