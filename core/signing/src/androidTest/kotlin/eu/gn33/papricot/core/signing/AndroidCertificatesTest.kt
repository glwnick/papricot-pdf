// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import android.os.DeadObjectException
import android.security.KeyChainException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.engine.TestCertificates
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.cert.X509Certificate

/** Which of Android's own certificates the app remembers (docs/adr/0060-certificates.md). */
@RunWith(AndroidJUnit4::class)
class AndroidCertificatesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val directory = File(instrumentation.targetContext.cacheDir, "android-certificates-test")
    private val chain = TestCertificates.load(instrumentation.context.assets.open(TestCertificates.LEGACY)).second.toTypedArray()

    /** What Android answers when asked for a certificate. */
    private var answer: () -> Array<X509Certificate>? = { chain }
    private val certificates = AndroidCertificates(instrumentation.targetContext, directory) { answer() }

    @After
    fun clear() {
        directory.deleteRecursively()
    }

    @Test
    fun oneAndroidDoesNotAnswerForNowIsStillThereLater() {
        assertThat(certificates.add("work")).isNotNull()
        answer = { throw KeyChainException(DeadObjectException()) }
        assertThat(certificates.all()).isEmpty()
        answer = { chain }
        assertThat(certificates.all()).hasSize(1)
    }

    @Test
    fun oneRemovedInAndroidOrTakenBackFromTheAppIsForgotten() {
        for (gone in listOf({ null }, { throw KeyChainException(IllegalStateException("not granted")) })) {
            answer = { chain }
            assertThat(certificates.add("work")).isNotNull()
            answer = gone
            assertThat(certificates.all()).isEmpty()
            assertThat(certificates.count).isEqualTo(0)
        }
    }
}
