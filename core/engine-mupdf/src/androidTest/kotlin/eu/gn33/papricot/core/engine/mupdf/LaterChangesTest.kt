// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.testing.engine.ValidationFixtures
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/** What the engine says changed after each signature in the fixtures is what pyHanko says (docs/adr/0062-signature-validation.md). */
@RunWith(AndroidJUnit4::class)
class LaterChangesTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun changesAfterEachSignatureAreToldAsPyHankoDoes() = runTest {
        for ((file, expected) in ValidationFixtures.expected(context)) {
            context.assetSource(ValidationFixtures.assetOf(file)).use { source ->
                MuPdfDocumentEngine().openOrFail(source).use { session ->
                    val found = session.signatures()
                    assertWithMessage(file).that(found).hasSize(expected.size)
                    for ((signature, told) in found.zip(expected)) {
                        // What pyHanko cannot read it says nothing of; the file ends with that signature.
                        val changes = STRICTER[file] ?: if (told.isReadable) told.later else LaterChanges.None
                        assertWithMessage("$file, ${signature.fieldName}").that(signature.later).isEqualTo(changes)
                        assertWithMessage("$file, ${signature.fieldName}").that(signature.covered == null).isEqualTo(told.isUnclear)
                        if (told.isReadable) assertWithMessage(file).that(signature.fieldName).isEqualTo(told.field)
                    }
                }
            }
        }
    }

    private companion object {
        /**
         * A page refers to an object the signed version does not have, and which is written later: what the page shows
         * changes, which pyHanko takes for a detail.
         */
        val STRICTER = mapOf("written-ahead" to LaterChanges.Other)
    }
}
