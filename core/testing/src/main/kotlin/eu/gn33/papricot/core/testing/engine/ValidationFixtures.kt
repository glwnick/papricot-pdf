// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import android.content.Context
import eu.gn33.papricot.core.engine.api.LaterChanges
import org.json.JSONArray
import org.json.JSONObject

/**
 * The signed documents `tools/fixtures/make_validation.py` makes, each left alone or changed in one way a signature tells,
 * and what pyHanko says of them with [TestCertificates]' root trusted.
 */
object ValidationFixtures {
    private const val FOLDER = "papricot-fixtures/validation"

    /** The asset of the document [name]. */
    fun assetOf(name: String): String = "$FOLDER/$name.pdf"

    /** What pyHanko says of the signatures of each document, by its name, in the order they were made. */
    fun expected(context: Context): Map<String, List<Told>> {
        val listed = JSONObject(context.assets.open("$FOLDER/expected.json").use { it.readBytes().decodeToString() })
        return listed.keys().asSequence().associateWith { name -> toldIn(listed.getJSONArray(name)) }
    }

    private fun toldIn(signatures: JSONArray): List<Told> = (0 until signatures.length()).map { Told(signatures.getJSONObject(it)) }

    /** What pyHanko says of one signature; of one it cannot read ([isReadable]) nothing else. */
    class Told(told: JSONObject) {
        val isReadable: Boolean = !told.has("unreadable")
        val field: String = told.optString("field")

        /** Whether the signed bytes are as they were, the signature over them is right, and its certificate is trusted. */
        val isIntact: Boolean = told.optBoolean("intact")
        val isValid: Boolean = told.optBoolean("valid")
        val isTrusted: Boolean = told.optBoolean("trusted")

        /** Whether it is not clear what it covers. */
        val isUnclear: Boolean = told.optString("coverage") == "UNCLEAR"
        val later: LaterChanges = if (isUnclear) LaterChanges.Unknown else changesIn(told.optString("changes"))

        private fun changesIn(level: String): LaterChanges = when (level) {
            "NONE", "" -> LaterChanges.None
            "LTA_UPDATES" -> LaterChanges.Details
            "FORM_FILLING" -> LaterChanges.Forms
            "OTHER" -> LaterChanges.Other
            else -> error("Not a kind of change: $level")
        }
    }
}
