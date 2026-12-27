// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.jvm.library)
}

dependencies {
    testImplementation(libs.konsist)
}

tasks.withType<Test>().configureEach {
    // The rules read every source file of the repository, so any change there must rerun them.
    inputs.files(
        fileTree(rootDir) {
            include("**/*.kt", "**/*.kts")
            exclude("**/build/**", "**/.gradle/**", "third_party/mupdf/**")
        },
        rootProject.file("docs/testing.md"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
}
