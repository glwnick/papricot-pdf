// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    `kotlin-dsl`
}

group = "eu.gn33.papricot.buildlogic"

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.compose.gradlePlugin)
    compileOnly(libs.ksp.gradlePlugin)
    compileOnly(libs.hilt.gradlePlugin)
    compileOnly(libs.room.gradlePlugin)
    compileOnly(libs.protobuf.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = libs.plugins.papricot.android.application.get().pluginId
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = libs.plugins.papricot.android.library.get().pluginId
            implementationClass = "AndroidLibraryConventionPlugin"
        }
        register("androidCompose") {
            id = libs.plugins.papricot.android.compose.get().pluginId
            implementationClass = "AndroidComposeConventionPlugin"
        }
        register("androidFeature") {
            id = libs.plugins.papricot.android.feature.get().pluginId
            implementationClass = "AndroidFeatureConventionPlugin"
        }
        register("androidMacrobenchmark") {
            id = libs.plugins.papricot.android.macrobenchmark.get().pluginId
            implementationClass = "AndroidMacrobenchmarkConventionPlugin"
        }
        register("androidEndToEnd") {
            id = libs.plugins.papricot.android.e2e.get().pluginId
            implementationClass = "AndroidEndToEndConventionPlugin"
        }
        register("benchmarkDocuments") {
            id = libs.plugins.papricot.benchmark.documents.get().pluginId
            implementationClass = "BenchmarkDocumentsConventionPlugin"
        }
        register("quality") {
            id = libs.plugins.papricot.quality.get().pluginId
            implementationClass = "QualityConventionPlugin"
        }
        register("androidHilt") {
            id = libs.plugins.papricot.android.hilt.get().pluginId
            implementationClass = "AndroidHiltConventionPlugin"
        }
        register("androidRoom") {
            id = libs.plugins.papricot.android.room.get().pluginId
            implementationClass = "AndroidRoomConventionPlugin"
        }
        register("androidProtobuf") {
            id = libs.plugins.papricot.android.protobuf.get().pluginId
            implementationClass = "AndroidProtobufConventionPlugin"
        }
        register("jvmLibrary") {
            id = libs.plugins.papricot.jvm.library.get().pluginId
            implementationClass = "JvmLibraryConventionPlugin"
        }
    }
}
