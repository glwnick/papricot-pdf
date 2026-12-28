// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Builds the vendored MuPDF (third_party/mupdf) with its own ndk-build script and packages
// its official Java bindings (com.artifex.mupdf.fitz). Only :core:engine-mupdf may depend on this.

plugins {
    alias(libs.plugins.papricot.android.library)
}

val mupdfDir = rootProject.layout.projectDirectory.dir("third_party/mupdf")
// MuPDF features the app does not use yet, left out with MuPDF's own switches (include/mupdf/fitz/config.h); each comes
// back with the feature that needs it (docs/adr/0011-engine-size.md). Readers of other formats (XPS, SVG, comic books,
// images, EPUB, FB2, MOBI, plain text, Office, Markdown, HTML), writers of other formats (Word, ODT, OCR) and
// hyphenation. The HTML layout engine stays: PDF itself needs it for rich-text annotations and form fields.
val mupdfFeatureFlags = listOf(
    "XPS", "SVG", "CBZ", "IMG", "HTML", "EPUB", "FB2", "MOBI", "TXT", "OFFICE", "MD",
    "OCR_OUTPUT", "DOCX_OUTPUT", "ODT_OUTPUT", "HYPHEN",
).joinToString(" ") { "-DFZ_ENABLE_$it=0" } + " -DFZ_ENABLE_HTML_ENGINE=1"
val ownSources =
    listOf(
        "cff_numbers.c",
        "compressing.c",
        "content_walk.c",
        "cut_paths.c",
        "dictionary_entries.c",
        "font_files.c",
        "growing_realloc.c",
        "hidden_layers.c",
        "inline_pictures.c",
        "joined_letters.c",
        "layers.c",
        "own_calls.c",
        "own_journal.c",
        "page_letters.c",
        "page_tree.c",
        "passwords.c",
        "pictures.c",
        "redacting.c",
        "redactions.c",
        "reserved_numbers.c",
        "shown_text.c",
        "signature_extras.c",
        "stamp_looks.c",
        "text_fonts.c",
        "undone_resources.c",
        "word_texts.c",
        "write_document.c",
    )
val wrappedFunctions = listOf(
    "realloc",
    "fz_new_context_imp",
    "pdf_dict_gets",
    "pdf_redo",
    "pdf_undo",
    "pdf_abandon_operation",
    "pdf_select_layer_config",
    "pdf_xref_store_unsaved_signature",
    "pdf_write_document",
    "pdf_authenticate_password",
    "pdf_is_ocg_hidden",
    "pdf_redact_page",
    "pdf_filter_xobject_instance",
    "pdf_load_inline_image",
    "fz_advance_glyph",
    "pdf_add_cid_font",
    "pdf_annot_is_standard_stamp",
    "pdf_set_annot_appearance_from_display_list",
    "pdf_page_write",
    "pdf_new_pdf_device",
    "fz_draw_story",
    "fz_new_stext_device",
)
// Fonts are read with FreeType and cut with HarfBuzz to write text with them (text_fonts.c).
val fontHeaders = listOf("thirdparty/freetype/include", "thirdparty/harfbuzz/src")
    .joinToString(" ") { "-I${mupdfDir.dir(it).asFile.absolutePath}" }
val extraCompilerFlags =
    "-fstack-clash-protection -ffile-prefix-map=${rootDir.absolutePath}/= $fontHeaders $mupdfFeatureFlags"

android {
    namespace = "eu.gn33.papricot.thirdparty.mupdf"

    defaultConfig {
        // Keeps the Java bindings intact under R8 in apps that use this library (see the file).
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            ndkBuild {
                arguments += listOf(
                    // Half the cores: a C compiler per core, next to Gradle and two emulators, ran the machine out of memory.
                    "-j${(Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)}",
                    // NDK defaults already add -fstack-protector-strong, _FORTIFY_SOURCE, RELRO, BIND_NOW,
                    // a non-executable stack and 16 KB page alignment; scripts/check-native-libs.sh verifies them.
                    // -ffile-prefix-map turns the absolute source paths that ndk-build passes (and that end up in
                    // __FILE__) into repository-relative ones, so the library does not depend on where the tree is
                    // checked out; scripts/check-reproducible.sh verifies it.
                    // C++ code (HarfBuzz) takes its flags from MUPDF_EXTRA_CPPFLAGS, so both get the same ones.
                    "MUPDF_EXTRA_CFLAGS=$extraCompilerFlags",
                    "MUPDF_EXTRA_CPPFLAGS=$extraCompilerFlags",
                    // Large blocks grow with room to spare, so a new object does not copy a long document's whole table of
                    // objects; an entry of a dictionary is found by its place; layers of inserted pages count; numbers kept
                    // free stay so; the app adds to a digital signature while MuPDF makes it; and writing a document leaves
                    // it as it was (see the files). Both variables are MuPDF's own ways to add to its library.
                    "ADD_SOURCE_FILES=${ownSources.joinToString(" ") { "${projectDir.absolutePath}/src/main/c/$it" }}",
                    "MUPDF_EXTRA_LDFLAGS=" + wrappedFunctions.joinToString(" ") { "-Wl,--wrap=$it" },
                )
            }
        }
    }

    externalNativeBuild {
        ndkBuild {
            path = mupdfDir.file("platform/java/Android.mk").asFile
        }
    }

    sourceSets {
        getByName("main") {
            java.srcDir(mupdfDir.dir("platform/java/src"))
        }
    }

    // Vendored upstream code: our strict lint gate applies to our own modules, not to MuPDF's sources.
    lint {
        abortOnError = false
        warningsAsErrors = false
        checkReleaseBuilds = false
    }
}

// MuPDF marks two methods deprecated only in Javadoc, which javac reports on every build.
// The vendored code is never edited (third_party/README.md), so that one warning category is turned off here.
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Xlint:-dep-ann")
}
