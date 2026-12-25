// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApkSigningConfig
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import eu.gn33.papricot.buildlogic.BASE_PACKAGE
import eu.gn33.papricot.buildlogic.CheckManifestPermissionsTask
import eu.gn33.papricot.buildlogic.PROFILING_BUILD_TYPE
import eu.gn33.papricot.buildlogic.ThirdPartyLicensesTask
import eu.gn33.papricot.buildlogic.ThirdPartyList
import eu.gn33.papricot.buildlogic.addInstrumentationTestBasics
import eu.gn33.papricot.buildlogic.configureKotlinCompilation
import eu.gn33.papricot.buildlogic.intVersion
import eu.gn33.papricot.buildlogic.javaTarget
import eu.gn33.papricot.buildlogic.libs
import eu.gn33.papricot.buildlogic.stringVersion
import eu.gn33.papricot.buildlogic.unpackagedResources
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType

/** The environment variable naming the upload keystore; set only by scripts/build-release.sh. */
private const val UPLOAD_KEYSTORE = "PAPRICOT_UPLOAD_KEYSTORE"

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("com.android.application")

        extensions.configure<ApplicationExtension> {
            namespace = BASE_PACKAGE
            compileSdk = libs.intVersion("compileSdk")
            compileSdkMinor = libs.intVersion("compileSdkMinor")
            ndkVersion = libs.stringVersion("ndk")

            defaultConfig {
                applicationId = BASE_PACKAGE
                minSdk = libs.intVersion("minSdk")
                targetSdk = libs.intVersion("targetSdk")
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                // Supported CPU types (PLAN.md section 5.1); x86_64 also serves the emulators.
                ndk {
                    abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
                }
            }

            compileOptions {
                sourceCompatibility = javaTarget
                targetCompatibility = javaTarget
            }

            configureBuildTypes(this@with)

            packaging.resources.excludes += unpackagedResources

            dependenciesInfo {
                // The dependency metadata block is encrypted for Google only and cannot be audited; F-Droid rejects it.
                includeInApk = false
                includeInBundle = false
            }

            lint {
                warningsAsErrors = true
                abortOnError = true
                lintConfig = rootProject.file("config/lint/lint.xml")
                // Each module runs its own lint with its own rules; vendored code is exempt from ours.
                checkDependencies = false
            }
        }

        configureKotlinCompilation()
        addInstrumentationTestBasics()
        registerPermissionCheck()
        registerThirdPartyLicenses()
    }

    /** Release (with the upload key when scripts/build-release.sh gives it), and two builds measured like release. */
    private fun ApplicationExtension.configureBuildTypes(project: Project) {
        buildTypes {
            getByName("release") {
                signingConfig = project.uploadSigning()
                // Symbol names of the native libraries go into the bundle's metadata, never into the app, so
                // Google Play can show readable stacks for native crashes it reports to the publisher.
                ndk.debugSymbolLevel = "SYMBOL_TABLE"
                // The commit would make the APK depend on where the sources came from (a clone or an archive), and the
                // release must be the same from both (scripts/check-reproducible.sh).
                vcsInfo.include = false
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            }
            // The release build, signed with the local debug key and profileable from the shell, so benchmarks
            // and manual speed checks measure exactly what users get. Never distributed.
            create("benchmark") {
                initWith(getByName("release"))
                signingConfig = signingConfigs.getByName("debug")
                matchingFallbacks += "release"
            }
            // The release build without R8, only to record the Baseline Profile with readable names
            // (scripts/update-baseline-profile.sh); the release build maps the profile through R8 itself.
            create(PROFILING_BUILD_TYPE) {
                initWith(getByName("release"))
                isMinifyEnabled = false
                isShrinkResources = false
                signingConfig = signingConfigs.getByName("debug")
                matchingFallbacks += "release"
            }
        }
    }

    /**
     * The upload key for Google Play (docs/adr/0032-play-release.md), or null. It never enters the repository: only
     * scripts/build-release.sh sets these variables, so every other build, the reproducible build included, stays
     * unsigned. Google Play signs what users get with the app signing key it holds.
     */
    private fun Project.uploadSigning(): ApkSigningConfig? {
        val keystore = providers.environmentVariable(UPLOAD_KEYSTORE).orNull ?: return null
        return extensions.getByType<ApplicationExtension>().signingConfigs.create("upload") {
            storeFile = file(keystore)
            storePassword = providers.environmentVariable("PAPRICOT_UPLOAD_KEYSTORE_PASSWORD").orNull
            keyAlias = providers.environmentVariable("PAPRICOT_UPLOAD_KEY_ALIAS").orNull
            keyPassword = providers.environmentVariable("PAPRICOT_UPLOAD_KEY_PASSWORD").orNull
        }
    }

    /**
     * Writes the licenses screen's assets for every variant from `third-party.toml`, failing when it misses a bundled
     * library (docs/adr/0030-settings-about-licenses.md); stale entries fail the release variant, which is what ships.
     */
    private fun Project.registerThirdPartyLicenses() {
        val list = layout.projectDirectory.file("third-party.toml")
        val repository = rootProject.layout.projectDirectory
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants { variant ->
                val variantName = variant.name.replaceFirstChar { it.uppercase() }
                val task = tasks.register<ThirdPartyLicensesTask>("generate${variantName}ThirdPartyLicenses") {
                    group = "build"
                    description =
                        "Checks the third-party list against the ${variant.name} classpath and writes the licenses screen's assets."
                    components.set(list)
                    this.repository.set(repository)
                    texts.from(
                        providers.fileContents(list).asText.map { text ->
                            ThirdPartyList.parse(text).flatMap { it.texts }.distinct().map { repository.file(it) }
                        },
                    )
                    texts.from(repository.file(ThirdPartyLicensesTask.APP_LICENSE))
                    libraries.set(variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { it.libraries() })
                    failOnUnused.set(variant.name == "release")
                    output.set(layout.buildDirectory.dir("generated/thirdPartyLicenses/${variant.name}"))
                }
                variant.sources.assets?.addGeneratedSourceDirectory(task, ThirdPartyLicensesTask::output)
            }
        }
    }

    /** Adds `check<Variant>ManifestPermissions` for every variant and wires all of them into `check`. */
    private fun Project.registerPermissionCheck() {
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants { variant ->
                val variantName = variant.name.replaceFirstChar { it.uppercase() }
                tasks.register<CheckManifestPermissionsTask>("check${variantName}ManifestPermissions") {
                    group = "verification"
                    description = "Fails if the merged ${variant.name} manifest has a permission outside permissions-allowlist.txt."
                    mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
                    allowlist.set(layout.projectDirectory.file("permissions-allowlist.txt"))
                    applicationId.set(variant.applicationId)
                    report.set(layout.buildDirectory.file("reports/permissions/${variant.name}.txt"))
                }
            }
        }
        tasks.named("check").configure {
            dependsOn(tasks.withType<CheckManifestPermissionsTask>())
        }
    }
}

/** Every external library reachable from this component, as `group:module:version`, sorted. */
private fun ResolvedComponentResult.libraries(): List<String> {
    val seen = mutableSetOf<ResolvedComponentResult>()
    val pending = ArrayDeque(listOf(this))
    while (pending.isNotEmpty()) {
        val component = pending.removeFirst()
        if (!seen.add(component)) continue
        component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { pending += it.selected }
    }
    return seen.mapNotNull { it.id as? ModuleComponentIdentifier }.map { "${it.group}:${it.module}:${it.version}" }.distinct().sorted()
}
