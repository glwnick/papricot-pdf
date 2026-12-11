// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/** Websites whose names have other letters than a to z, as [ExternalAddress] shows and opens them. */
@RunWith(AndroidJUnit4::class)
class WebsiteNamesTest {
    @Test
    fun lettersThatLookLikeOthersDoNotPassForAnotherWebsite() {
        // The first letter is Cyrillic.
        val address = ExternalAddress.of("https://user@\u0430pple.com:80/store")
        assertThat(address.text).isEqualTo("https://user@xn--pple-43d.com:80/store")
        assertThat(address.host?.let(address.text::substring)).isEqualTo("xn--pple-43d.com")
        assertThat(address.canOpen).isTrue()
    }

    @Test
    fun namesAreTheOnesBrowsersOpen() {
        assertThat(ExternalAddress.of("https://M\u00FCnchen.example").text).isEqualTo("https://xn--mnchen-3ya.example")
        // Once it was the same website as "strasse"; today it is another one.
        assertThat(ExternalAddress.of("https://stra\u00DFe.example").text).isEqualTo("https://xn--strae-oqa.example")
    }

    @Test
    fun aNameThatHidesASlashDoesNotOpen() {
        // A wide slash, which browsers read as a slash or refuse.
        assertThat(ExternalAddress.of("https://evil.example\uFF0F.bank.example/").canOpen).isFalse()
    }
}
