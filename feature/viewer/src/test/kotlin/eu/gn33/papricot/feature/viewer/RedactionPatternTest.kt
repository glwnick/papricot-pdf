// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class RedactionPatternTest {
    private fun found(pattern: RedactionPattern, text: String) = pattern.find(text).map(text::substring)

    private fun assertFinds(pattern: RedactionPattern, vararg texts: String) {
        for (text in texts) assertWithMessage(text).that(found(pattern, "Call $text, then rest.")).containsExactly(text)
    }

    private fun assertFindsNothing(pattern: RedactionPattern, vararg texts: String) {
        for (text in texts) assertWithMessage(text).that(found(pattern, "It is $text, then rest.")).isEmpty()
    }

    @Test
    fun emailAddresses() {
        assertFinds(
            RedactionPattern.Email,
            "ana@example.com",
            "ana.maria+news@mail.example.co.uk",
            "o'neil_7@ex-ample.org",
            "dana@bücher.example",
        )
        assertFindsNothing(RedactionPattern.Email, "ana@", "@example.com", "ana @ example.com", "ana@example")
        assertThat(found(RedactionPattern.Email, "Write to <a@b.ro>; or c@d.ro.")).containsExactly("a@b.ro", "c@d.ro").inOrder()
    }

    @Test
    fun cardNumbers() {
        assertFinds(
            RedactionPattern.Card,
            "4111111111111111",
            "4111 1111 1111 1111",
            "5555-5555-5555-4444",
            "3782 822463 10005",
            "378282246310005",
            "6304000000000000",
        )
        // The last digit is wrong, or it begins as no card does.
        assertFindsNothing(RedactionPattern.Card, "4111 1111 1111 1112", "1111 1111 1111 1117", "411111", "0000 0000 0000 0000")
        assertThat(found(RedactionPattern.Card, "Card 4111 1111 1111 1111 12/26 or 5555 5555 5555 4444"))
            .containsExactly("4111 1111 1111 1111", "5555 5555 5555 4444").inOrder()
    }

    @Test
    fun phoneNumbers() {
        assertFinds(
            RedactionPattern.Phone,
            "+40 722 123 456",
            "+40722123456",
            "0722123456",
            "0722.123.456",
            "(212) 555-0173",
            "+1 (212) 555-0173",
            "020 7946 0958",
            "555-0173",
            "12 34 56 78",
            "0040 21 312 34 56",
            "+972-3-555-0123",
        )
        assertFindsNothing(
            RedactionPattern.Phone,
            "2026-12-27",
            "27.12.2026",
            "2026-12-27 10",
            "1.234.567",
            "12 345 678",
            "1234567,89",
            "192.168.100.200",
            "1998-2024",
            "4111 1111 1111 1111",
            "12345678",
            "AB1234567890",
            "123",
        )
        assertThat(found(RedactionPattern.Phone, "0722 123 456 0733 123 456 / 27.12.2026"))
            .containsExactly("0722 123 456", "0733 123 456").inOrder()
    }

    @Test
    fun numbersThatGoOnInTheNextLine() {
        assertThat(found(RedactionPattern.Card, "Card 4111 1111\n1111 1111, thanks")).containsExactly("4111 1111\n1111 1111")
        assertThat(found(RedactionPattern.Phone, "Call +40 722 123\n456 today")).containsExactly("+40 722 123\n456")
        // One below the other they are numbers of their own.
        assertThat(found(RedactionPattern.Phone, "555-0173\n555-0174\n555-0175"))
            .containsExactly("555-0173", "555-0174", "555-0175").inOrder()
        assertThat(found(RedactionPattern.Phone, "1000\n2000\n3000")).isEmpty()
        // A whole number ends with its line, whatever the next one begins with.
        assertThat(found(RedactionPattern.Phone, "+1 555 0142 368\n12 March 2027")).containsExactly("+1 555 0142 368")
        assertThat(found(RedactionPattern.Phone, "+40 722 123 456\n14 Orchard Lane")).containsExactly("+40 722 123 456")
        // Some are longer, so what follows belongs to them unless a word comes after it.
        assertThat(found(RedactionPattern.Phone, "Call +49 151 23 45 67\n89.")).containsExactly("+49 151 23 45 67\n89")
    }

    /** A page may hold a million characters without a space, which a careless pattern goes through a million times. */
    @Test
    fun longTextsTakeNoLongerThanTheirLength() {
        val texts = listOf("a".repeat(LONG), "1".repeat(LONG), "1 ".repeat(LONG / 2), "a@a.".repeat(LONG / 4), "0123456 ".repeat(LONG / 8))
        for (pattern in RedactionPattern.entries) {
            for (text in texts) {
                val time = measureTime { val _ = pattern.find(text) }
                assertWithMessage("$pattern in ${text.take(8)}").that(time).isLessThan(5.seconds)
            }
        }
    }

    private companion object {
        const val LONG = 400_000
    }
}
