// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.tools.architecture.tests

import com.google.common.truth.Truth.assertThat
import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import org.junit.Test
import java.io.File

/**
 * Rules from PLAN.md and the ADRs that the compiler cannot enforce, checked over every Kotlin file in the repository.
 * Each failure names the offending files.
 */
class ArchitectureTest {
    private val files: List<SourceFile> = Konsist.scopeFromProject().files
        .map { SourceFile(it) }
        .filterNot { it.path.startsWith("third_party/") }

    @Test
    fun theRulesSeeTheWholeRepository() {
        // Guards against a scope that silently finds nothing, which would make every rule below pass.
        assertThat(files.map { it.module }.toSet()).containsAtLeast(":app", ":core:engine-mupdf", ":core:engine-ipc", ":feature:viewer")
    }

    @Test
    fun noCodeUsesNetworkApis() {
        val offenders = files.filter { file -> file.imports.any { name -> NETWORK_PACKAGES.any { name.startsWith(it) } } }
        assertThat(offenders.map { "${it.path}: ${it.imports.filter { name -> NETWORK_PACKAGES.any(name::startsWith) }}" }).isEmpty()
    }

    @Test
    fun onlyTheMuPdfEngineModuleUsesMuPdf() {
        val offenders = files.filter { it.module != ":core:engine-mupdf" && it.imports.any { name -> name.startsWith("com.artifex.") } }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    @Test
    fun featureModulesDoNotUseEachOther() {
        val offenders = files.filter { it.module.startsWith(":feature:") }.filter { file ->
            file.imports.any { it.startsWith("$OWN_PACKAGE.feature.") && !it.startsWith("${file.expectedPackagePrefix}.") }
        }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    @Test
    fun featureModulesUseTheEngineOnlyThroughItsApi() {
        val forbidden = listOf("$OWN_PACKAGE.core.engine.ipc.", "$OWN_PACKAGE.core.engine.mupdf.", "$OWN_PACKAGE.thirdparty.")
        val offenders = files.filter { it.module.startsWith(":feature:") && it.imports.any { name -> forbidden.any(name::startsWith) } }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    @Test
    fun packagesFollowModulePaths() {
        val offenders = files
            .filter { file -> PACKAGED_MODULE_GROUPS.any { file.module.startsWith(it) } }
            .filterNot { it.packageName.startsWith(it.expectedPackagePrefix) }
        assertThat(offenders.map { "${it.path} is in ${it.packageName}, expected ${it.expectedPackagePrefix}" }).isEmpty()
    }

    @Test
    fun viewModelsLiveInFeatureModulesAndSayWhatTheyAre() {
        val viewModels = Konsist.scopeFromProject().classes().filter { declaration ->
            declaration.hasParentWithName("ViewModel")
        }
        assertThat(viewModels.map { it.name }).isNotEmpty()
        val offenders = viewModels.filterNot { it.name.endsWith("ViewModel") && SourceFile.moduleOf(it.path).startsWith(":feature:") }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    @Test
    fun productionCodeDoesNotUseTestLibraries() {
        val testPackages = listOf("org.junit.", "com.google.common.truth.", "kotlinx.coroutines.test.", "androidx.test.")
        val offenders = files
            .filter { it.sourceSet == "main" && it.module !in TEST_CODE_MODULES }
            .filter { file -> file.imports.any { name -> testPackages.any(name::startsWith) } }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    /** Buttons come from `:core:ui`, which marks them while they have the keyboard's focus (ADR 0024). */
    @Test
    fun buttonsShowWhenTheyHaveTheKeyboardsFocus() {
        val offenders = files.filter { it.module != ":core:ui" && it.sourceSet == "main" }.filter { file ->
            file.imports.any { it in MATERIAL_BUTTONS } ||
                MATERIAL_BUTTON_BY_FULL_NAME.containsMatchIn(file.text) ||
                // Konsist names a wildcard import by its package.
                (MATERIAL3 in file.imports && MATERIAL_BUTTON_CALL.containsMatchIn(file.text))
        }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    /** Google's accessibility checks (touch targets, contrast, labels) run in every Compose UI test, before each test (ADR 0024). */
    @Test
    fun composeUiTestsCheckAccessibility() {
        val composeTests = files.filter { it.sourceSet != "main" && COMPOSE_RULE.containsMatchIn(it.text) }
        assertThat(composeTests).isNotEmpty()
        val offenders = composeTests.filterNot { CHECKS_BEFORE_EACH_TEST.containsMatchIn(it.text) }
        assertThat(offenders.map { it.path }).isEmpty()
    }

    /** What the app promises is listed with the tests that prove it, so a test that is renamed or removed must be missed there. */
    @Test
    fun theTestsNamedInTheTestingGuideExist() {
        val named = TEST_NAME.findAll(File(SourceFile.root, TESTING_GUIDE).readText()).map { it.groupValues[1] }.toSet()
        assertThat(named.size).isAtLeast(50)
        assertThat(named - files.map { it.path.substringAfterLast('/').removeSuffix(".kt") }.toSet()).isEmpty()
    }

    /** A Kotlin file with its location expressed in this repository's terms. */
    private class SourceFile(declaration: KoFileDeclaration) {
        val path: String = relativePath(declaration.path)
        val module: String = moduleOf(declaration.path)
        val sourceSet: String = Regex("/src/([^/]+)/").find(path)?.groupValues?.get(1) ?: ""
        val imports: List<String> = declaration.imports.map { it.name }
        val text: String = declaration.text
        val packageName: String = declaration.packagee?.name ?: ""
        val expectedPackagePrefix: String = OWN_PACKAGE + module.replace(':', '.').replace('-', '.')

        companion object {
            val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
                .first { File(it, "settings.gradle.kts").isFile && File(it, "gradle/libs.versions.toml").isFile }

            fun relativePath(path: String): String = File(path).relativeTo(root).invariantSeparatorsPath

            /** Gradle path of the module that owns [path], from the directory that holds its `src` folder. */
            fun moduleOf(path: String): String {
                val relative = relativePath(path)
                val modulePath = relative.substringBefore("/src/", missingDelimiterValue = "")
                return ":" + modulePath.replace('/', ':')
            }
        }
    }

    private companion object {
        const val OWN_PACKAGE = "eu.gn33.papricot"
        const val TESTING_GUIDE = "docs/testing.md"
        val TEST_NAME = Regex("""`(\w+(?:Test|Contract))`""")
        const val MATERIAL3 = "androidx.compose.material3"
        val BUTTON_NAMES = listOf("Button", "TextButton", "FilledTonalButton", "OutlinedButton", "ElevatedButton")
        val MATERIAL_BUTTONS = BUTTON_NAMES.map { "$MATERIAL3.$it" }
        val MATERIAL_BUTTON_BY_FULL_NAME = Regex("""\b${Regex.escape(MATERIAL3)}\.(${BUTTON_NAMES.joinToString("|")})\b""")
        val MATERIAL_BUTTON_CALL = Regex("""(?<![\w.])(${BUTTON_NAMES.joinToString("|")})\s*\(""")

        /** Any of Compose's test rules, however it is imported. */
        val COMPOSE_RULE = Regex("""\bcreate(Android|Empty)?ComposeRule\b""")

        /** A `@Before` function that starts with turning the checks on. */
        val CHECKS_BEFORE_EACH_TEST = Regex("""@Before\s+fun\s+\w+\(\)\s*\{\s*\w+\.enableAccessibilityChecks\(\)""")

        /** Modules whose main source set is test code: shared test support, and the Macrobenchmark and end-to-end test APKs. */
        val TEST_CODE_MODULES = setOf(":core:testing", ":benchmark:startup", ":e2e")

        /** Module groups whose packages follow their Gradle paths. */
        val PACKAGED_MODULE_GROUPS = listOf(":core:", ":feature:", ":tools:", ":benchmark:")

        /** The app has no network permission; these imports would mean code that tries to talk to a network anyway. */
        val NETWORK_PACKAGES = listOf(
            "java.net.",
            "javax.net.",
            "android.net.http.",
            "android.net.wifi.",
            "android.webkit.",
            "okhttp3.",
            "okio.",
            "retrofit2.",
            "io.ktor.",
            "com.android.volley.",
            "io.grpc.",
        )
    }
}
