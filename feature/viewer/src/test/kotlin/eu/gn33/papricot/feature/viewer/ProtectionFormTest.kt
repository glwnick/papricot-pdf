// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.model.DocumentPermission
import org.junit.Test

/** When what is typed in the protection dialog is complete, and what it asks for. */
class ProtectionFormTest {
    private val form = ProtectionForm()

    private fun type(field: TextFieldState, text: String) = field.setTextAndPlaceCursorAtEnd(text)

    private fun request(
        removes: Boolean = false,
        limits: Boolean = false,
        allowed: Set<Allowed> = emptySet(),
        needsOwner: Boolean = false,
    ) = form.request(removes, limits, allowed, needsOwner)

    @Test
    fun aPasswordIsTypedTwiceTheSame() {
        assertThat(request()).isNull()
        type(form.password, "one, two")
        assertThat(request()).isNull()
        type(form.repeated, "one, too")
        assertThat(form.isMistyped).isTrue()
        assertThat(request()).isNull()
        type(form.repeated, "one, two")

        val passwords = request()?.protection as Protection.Passwords
        assertThat(passwords.open?.value).isEqualTo("one, two")
        assertThat(passwords.owner.value).isEqualTo("one, two")
        assertThat(passwords.denied).isEmpty()
    }

    @Test
    fun anAccentTypedInTwoWaysIsTheSame() {
        type(form.password, "Caf\u00E9")
        type(form.repeated, "Cafe\u0301")
        assertThat(form.isMistyped).isFalse()
        assertThat(request()).isNotNull()
    }

    @Test
    fun aPasswordNoReaderReadsInFullIsRefused() {
        val long = "a".repeat(DocumentPassword.MAX_BYTES + 1)
        type(form.password, long)
        type(form.repeated, long)
        assertThat(ProtectionForm.isTooLong(form.password)).isTrue()
        assertThat(request()).isNull()
    }

    @Test
    fun limitsNeedAnOwnersPasswordOfTheirOwnAndSomethingDenied() {
        assertThat(request(limits = true)).isNull()
        type(form.owner, "owner")
        val passwords = request(limits = true, allowed = setOf(Allowed.Print, Allowed.Comment))?.protection as Protection.Passwords
        assertThat(passwords.open).isNull()
        assertThat(passwords.denied)
            .containsExactly(DocumentPermission.Copy, DocumentPermission.Edit, DocumentPermission.Assemble)
        assertThat(request(limits = true, allowed = Allowed.entries.toSet())).isNull()

        type(form.password, "owner")
        type(form.repeated, "owner")
        assertThat(form.isSameOwner).isTrue()
        assertThat(request(limits = true)).isNull()
    }

    @Test
    fun aDocumentThatLimitsItsReadersNeedsItsOwner() {
        assertThat(request(removes = true)?.protection).isEqualTo(Protection.None)
        assertThat(request(removes = true, needsOwner = true)).isNull()
        type(form.currentOwner, "now")
        val request = request(removes = true, needsOwner = true)
        assertThat(request?.protection).isEqualTo(Protection.None)
        assertThat(request?.owner?.value).isEqualTo("now")
        // What was typed for a document that does not need it is not passed on.
        assertThat(request(removes = true)?.owner).isNull()
    }

    @Test
    fun whatADocumentAllowsIsShownAsItIs() {
        assertThat(Allowed.of(emptySet())).containsExactlyElementsIn(Allowed.entries)
        assertThat(Allowed.of(setOf(DocumentPermission.PrintHighQuality, DocumentPermission.FillForms)))
            .containsExactly(Allowed.Copy, Allowed.Edit)
    }
}
