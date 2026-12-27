// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.text.Bidi
import java.util.Locale

/** What is put in a sentence leaves the sentence's order alone, in any language of the app ([isolated]). */
@RunWith(AndroidJUnit4::class)
class IsolatedTest {
    private val shipped = Locale.getDefault()

    @After
    fun restoreLanguage() = Locale.setDefault(shipped)

    private fun sizeIn(locale: Locale): String {
        Locale.setDefault(locale)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return fileSizeText(context.createConfigurationContext(Configuration().apply { setLocale(locale) }), SIZE)
    }

    @Test
    fun aSizeInAnEnglishSentenceOfAHebrewAppLeavesItsOrderAlone() {
        val sentence = "About ${sizeIn(Locale.forLanguageTag("he"))}, 25% smaller"
        val bidi = Bidi(sentence, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        val comma = sentence.indexOf(',')
        assertThat(bidi.getLevelAt(comma)).isEqualTo(bidi.baseLevel)
        assertThat(bidi.getLevelAt(comma + 2) % 2).isEqualTo(0)
    }

    @Test
    fun textsOfAnEnglishAppAreAsTheyAre() {
        assertThat(sizeIn(Locale.US)).isEqualTo("1.2 MB")
        assertThat(isolated("iv")).isEqualTo("iv")
    }

    @Test
    fun aHebrewNameInAnEnglishAppIsIsolated() {
        Locale.setDefault(Locale.US)
        assertThat(isolated("דנה")).isEqualTo("\u2068דנה\u2069")
    }

    private companion object {
        const val SIZE = 1_230_000L
    }
}
