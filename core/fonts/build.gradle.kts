// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.android.library)
}

dependencies {
    api(projects.core.model)

    androidTestImplementation(projects.core.testing)
}
