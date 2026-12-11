// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import com.android.build.api.dsl.LibraryExtension
import com.google.protobuf.gradle.ProtobufExtension
import eu.gn33.papricot.buildlogic.libs
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies

/**
 * Typed settings stored with Proto DataStore: messages in `src/main/proto` become Java lite classes (the small runtime
 * meant for Android) when the module builds. The module hands the app the R8 rules those classes need
 * (`build-logic/r8/protobuf-lite.pro`).
 */
class AndroidProtobufConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("com.google.protobuf")
        extensions.configure<ProtobufExtension> {
            protoc { artifact = libs.findLibrary("protobuf-protoc").get().get().toString() }
            generateProtoTasks {
                all().configureEach {
                    builtins.create("java") { option("lite") }
                }
            }
        }
        extensions.configure<LibraryExtension> {
            defaultConfig.consumerProguardFiles(rootProject.layout.projectDirectory.file("build-logic/r8/protobuf-lite.pro"))
        }
        dependencies {
            add("implementation", libs.findLibrary("protobuf-javalite").get())
            add("implementation", libs.findLibrary("androidx-datastore").get())
        }
    }
}
