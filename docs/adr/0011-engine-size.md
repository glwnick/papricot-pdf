# ADR 0011: Engine size: keep every font, leave out unused document formats

Status: accepted, 2026-11-28.

## Context

The Phase 1 backlog asked to trim MuPDF's built-in fonts for a smaller APK and faster install and load, on the assumption that fonts made up much of the 31 MB release APK.
`PLAN.md` section 7 targets under 35 MB per CPU type, including an OCR language later.

## Findings

The release APK holds MuPDF's native library once per CPU type (10.5 MB arm64, 7.5 MB armeabi-v7a, 11.0 MB x86_64), about 29 of its 31 MB.
Measured from the unstripped arm64 library, by symbol:

| Part | Size |
|---|---|
| Code (MuPDF, HarfBuzz, FreeType, MuJS, the image codecs, and readers and writers of other formats) | 4.9 MB |
| CJK character maps | 0.86 MB |
| Hyphenation patterns, all languages | 0.63 MB |
| Fonts: the URW versions of the standard PDF fonts | 0.59 MB |
| Brotli dictionary | 0.54 MB |
| ICC color profiles | 0.21 MB |

- **The fonts are small and all needed.**
  MuPDF's Android build already leaves out its large font groups (Noto, CJK and SIL fallback fonts; `TOFU_*` in its `Android.mk`).
  What remains are the substitutes for the standard PDF fonts, which every PDF that names Helvetica, Times or Courier without embedding them needs; leaving them out would render such text wrongly.
- **The CJK maps, Brotli and ICC data are needed by PDF itself**: CJK maps for Chinese, Japanese and Korean text, Brotli for streams compressed with the newer `BrotliDecode` filter, which MuPDF reads and writes (`pdf-stream.c`), ICC profiles for correct colors.
- **Readers and writers of other formats are not used**: the app opens only PDF (ADR 0003), and other formats come later (`PLAN.md` section 2.1, P1; conversion in Phase 5).

## Decision

- Every font, CJK map, Brotli and ICC data stay.
- MuPDF's readers of other formats (XPS, SVG, comic books, images, EPUB, FB2, MOBI, plain text, Office, Markdown, HTML), its writers of other formats (Word, ODT, OCR) and hyphenation are left out with MuPDF's own configuration switches (`FZ_ENABLE_*=0`, `include/mupdf/fitz/config.h`), set in `third_party/mupdf-android/build.gradle.kts`; the vendored code is unchanged.
  Each comes back with the feature that needs it.
- The HTML layout engine stays enabled (`FZ_ENABLE_HTML_ENGINE=1`): PDF needs it to draw rich-text annotations and form fields (`pdf-appearance.c`), which Phases 2 and 3 use.
- JavaScript (forms, Phase 3) and JPEG 2000 images stay.

## Result

| | Before | After |
|---|---|---|
| `libmupdf_java.so`, arm64-v8a | 10.51 MB | 9.24 MB |
| armeabi-v7a | 7.47 MB | 6.39 MB |
| x86_64 | 10.96 MB | 9.65 MB |
| Release APK, all three CPU types | 31.35 MB | 27.70 MB |

## Verification

- `DocumentEngineContract`, the MuPDF smoke test and `CorpusEngineTest` (all 3,866 corpus files opened, rendered and their page sizes read) pass on Android 9 and 17 with the smaller library, with no new differences.
- The benchmarks pass against their baselines.

## Consequences

- A device downloads the code of one CPU type when the app is installed from an app bundle (Play) or a per-CPU APK (F-Droid can build those); the universal APK, as for direct downloads, holds all three.
  Per-CPU APKs for releases are recommended when releases are set up (about 10 to 13 MB each instead of 28 MB); that is a decision about how releases are published, for the maintainer.
- Adding a format later means enabling its switch here, with its corpus and tests.
