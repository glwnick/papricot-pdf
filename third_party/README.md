# Vendored third-party code

Code in this folder is copied unmodified from upstream.
Never edit files under `third_party/mupdf/`; if a change is ever needed, keep it as a patch file next to it and document it here.
`scripts/verify-vendored.sh` checks that the vendored tree still matches the recorded hash.

## MuPDF 1.28.7

| Field | Value |
|---|---|
| Upstream | Artifex Software, https://mupdf.com |
| License | AGPL-3.0-or-later (bundled libraries in `mupdf/thirdparty/` keep their own licenses) |
| Source | https://mupdf.com/downloads/archive/mupdf-1.28.7-source.tar.gz |
| Archive SHA-256 | `4052527c5064dc15033f8c2d842665afd409be520c9f52945ef703e5dec9d3ea` |
| Tree hash | `417618ad6ad7e32551b9194797110dd7b0d47abfd3dd650bf51f90a0cfb60d64` (8016 files) |
| Vendored on | 2026-12-27 (1.28.6 before it, since 2026-11-26) |

Verification at vendoring time: Artifex publishes no checksum, so seven files (`source/pdf/pdf-write.c`, `source/pdf/pdf-object.c`, `source/pdf/pdf-xref.c`, `source/fitz/draw-device.c`, `include/mupdf/fitz/version.h`, `platform/java/jni/document.c`, `Makelists`) were compared byte for byte with the `1.28.7` tag on https://github.com/ArtifexSoftware/mupdf and all matched.

Tree hash definition: SHA-256 of the `sha256sum` listing of every file sorted in byte order (`LC_ALL=C`), computed inside `third_party/mupdf`; `scripts/verify-vendored.sh` computes it.

In git (since 2026-12-03) the folder is committed as it is, byte for byte, so a clone passes `scripts/verify-vendored.sh`.
MuPDF's own `.gitignore` and `.gitattributes` files would leave files out and convert line endings, so after an update add it with:

```bash
echo 'third_party/mupdf/** -text -ident -filter' >> .git/info/attributes   # once per clone
git add --force --all third_party/mupdf
```

## How it is built

`third_party/mupdf-android/` is the Gradle module (`:third_party:mupdf-android`) that compiles MuPDF's own `platform/java/Android.mk` with ndk-build and packages the official Java bindings (`com.artifex.mupdf.fitz`).
It adds source files of its own to the library through that makefile's own variables:
`src/main/c/growing_realloc.c` lets large blocks grow with room to spare (`docs/adr/0056-form-performance.md`), `src/main/c/undone_resources.c` has MuPDF forget what an undo took away (`docs/adr/0035-editing-in-the-engine.md`), `src/main/c/signature_extras.c` adds the app's part to a digital signature while MuPDF makes it (`docs/adr/0059-digital-signing.md`), `src/main/c/stamp_looks.c` writes what a stamp without a look is shown as (`docs/adr/0046-outline-stamps-flattening.md`), `src/main/c/write_document.c` keeps a document as unsaved and as protected as it was when it is written (`docs/adr/0036-saving.md`), `src/main/c/passwords.c` reads passwords with any character (`docs/adr/0074-password-protection.md`), `src/main/c/hidden_layers.c` takes what lies on hidden layers out of a page (`docs/adr/0075-removing-hidden-data.md`), `redactions.c`, `redacting.c`, `cut_paths.c` and `shown_text.c` take what lies under marks out of a page and `inline_pictures.c` keeps the pictures inside its content readable for others (`docs/adr/0080-redaction.md`), `src/main/c/text_fonts.c` and `cff_numbers.c` bring only the used letters of a font into a document, `font_files.c` reads the fonts people add, `word_texts.c` writes words so that other readers find them and `joined_letters.c` keeps joined Arabic letters in order (`docs/adr/0078-fonts-for-added-text.md`) and puts vertical lines together again (`docs/adr/0023-text-selection.md`) when a page is read, `own_journal.c` changes a document for a while with a journal of its own (`docs/adr/0079-text-on-pages.md`), `page_letters.c` gives the letters of a page all at once (`docs/adr/0082-tool-performance.md`), `own_calls.c` holds what the app's own functions share, and `src/main/c/compressing.c`, `content_walk.c` and `pictures.c` make documents smaller, the first as functions the app calls directly (`docs/adr/0076-compressing.md`).
Only `:core:engine-mupdf` may depend on it.
Our strict lint rules do not apply to vendored code; they apply to everything we write.

## Updating

1. Download the new source archive from https://mupdf.com/releases and record its SHA-256.
2. Cross-check several files against the matching git tag on GitHub.
3. Replace `third_party/mupdf/` completely, update the table above, and run `scripts/verify-vendored.sh --update`.
4. Read the upstream `CHANGES` file for security fixes and API changes, then run `scripts/check-all.sh --device`.
