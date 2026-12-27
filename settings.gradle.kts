// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "papricot"

include(":app")

// Core modules: shared infrastructure. Only :core:engine-mupdf may know about MuPDF.
include(
    ":core:model",
    ":core:engine-api",
    ":core:engine-mupdf",
    ":core:fonts",
    ":core:engine-ipc",
    ":core:rendering",
    ":core:storage",
    ":core:settings",
    ":core:signing",
    ":core:ui",
    ":core:testing",
)

// Feature modules: depend only on :core:*, never on each other.
include(
    ":feature:home",
    ":feature:viewer",
    ":feature:annotate",
    ":feature:forms",
    ":feature:sign",
    ":feature:organize",
    ":feature:tools",
    ":feature:edit",
    ":feature:scan",
    ":feature:ocr",
    ":feature:settings",
)

// Vendored third-party code, built from source (see third_party/README.md).
include(":third_party:mupdf-android")

// Benchmarks (docs/adr/0007-benchmarks.md): shared support with the generated documents, app startup and opening,
// engine operations.
include(
    ":benchmark:common",
    ":benchmark:startup",
    ":benchmark:engine",
)

// Test-only module: architecture and privacy rules checked with Konsist over all sources.
// End-to-end tests that drive the app from outside its process, so they can stop and start it (docs/adr/0017-recents.md).
include(":e2e")
include(":tools:architecture-tests")
