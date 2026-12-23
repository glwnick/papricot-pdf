// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.WidgetId

/**
 * What `scripts.pdf` contains (written by `tools/fixtures/make_scripts.py`), for [FormScriptsContract]: a form whose
 * scripts check, format, calculate, ask, speak, reach for what the app does not allow, and never end.
 */
object ScriptsDocument {
    const val ASSET: String = "papricot-fixtures/scripts.pdf"

    /** Numbers, whose product is [TOTAL] (read-only, two decimals). */
    val QUANTITY: WidgetId = WidgetId(10)
    val PRICE: WidgetId = WidgetId(11)
    val TOTAL: WidgetId = WidgetId(12)

    /** [TOTAL] by the percentage chosen in [RATE], whose choices "0", "10" and "20" show other text (read-only). */
    val TAX: WidgetId = WidgetId(13)
    val RATE: WidgetId = WidgetId(14)

    /** A checkbox: 10 % off [GRAND], by a function of the document's own script. */
    val MEMBER: WidgetId = WidgetId(15)

    /** On page 2, [TOTAL] and [TAX] together (read-only). */
    val GRAND: WidgetId = WidgetId(16)

    /** Five digits. */
    val ZIP: WidgetId = WidgetId(17)

    /** A date as mm/dd/yyyy. */
    val BORN: WidgetId = WidgetId(18)

    /** A number from 1 to 5. */
    val RATING: WidgetId = WidgetId(19)

    /** Written in capitals. */
    val SHOUT: WidgetId = WidgetId(20)

    /** Asks "Replace the name?", yes or no, and takes the value only for yes. */
    val ASKS: WidgetId = WidgetId(21)

    /** Says "Thank you, " and the value. */
    val SPEAKS: WidgetId = WidgetId(22)

    /** A script that never ends. */
    val ENDLESS: WidgetId = WidgetId(23)

    /** Tries links, menus, printing, mail, files and the network, then writes "tried 11" into [LOG]. */
    val FORBIDDEN: WidgetId = WidgetId(24)
    val LOG: WidgetId = WidgetId(25)

    /** Any text turns the checkbox [BOX] on and shows [MORE], a hidden field on page 2. */
    val ALL: WidgetId = WidgetId(26)
    val BOX: WidgetId = WidgetId(27)
    val MORE: WidgetId = WidgetId(28)

    /** Holds "as it is", and has no script. */
    val PLAIN: WidgetId = WidgetId(29)
}
