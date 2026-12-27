# ADR 0005: Static analysis, architecture rules, dependency checksums, tracker scan and license headers

Status: accepted, 2026-11-27.

## Context

`PLAN.md` section 8.3 lists blocking quality gates beyond Android lint and tests: detekt, ktlint, Konsist architecture rules, a tracker scan, dependency verification and REUSE license checks.
All of them run locally in `scripts/check-all.sh`; the project has no hosted CI (`PLAN.md` section 19, decision 12).
None may use a baseline, and every one must be shown to fail when it should.

## Decision

- **detekt 1.23.8 with its ktlint-based formatting rules**, run as the detekt command-line tool from a root `detekt` task (`QualityConventionPlugin`, `DetektTask`), part of `check`.
  The command line avoids depending on how AGP 9's built-in Kotlin exposes source sets to detekt's Gradle plugin.
  `config/detekt/detekt.yml` builds on detekt's defaults; every change there has its reason written next to it (Compose naming and parameter conventions, 140-character lines for every wrapping rule, guard clauses).
  `./gradlew detektFormat` applies automatic formatting fixes; it is never part of `check`.
  The 2.0 line of detekt is still alpha, so the stable 1.23 line is used.
- **Konsist 0.18.1** in the test-only module `:tools:architecture-tests` checks rules the compiler cannot:
  - no network API imports anywhere;
  - only `:core:engine-mupdf` imports MuPDF;
  - feature modules use neither each other nor the engine implementations;
  - packages follow module paths;
  - ViewModels live in feature modules and are named so;
  - production code does not use test libraries.
  A guard test fails if the scan ever finds nothing, and planting a violation made all seven rules fail.
- **Gradle dependency verification** with SHA-256 checksums in `gradle/verification-metadata.xml` (generated, never edited by hand).
  Corrupting one recorded checksum made the build refuse that library.
  After adding or upgrading a dependency, regenerate it with `./gradlew --write-verification-metadata sha256 build assembleAndroidTest detekt`, review the new entries, and run the device tests.
  A cache filled by earlier builds hides an entry that is missing, and Gradle does not write it then either.
  Before a release, build once with a new, empty `GRADLE_USER_HOME`; if an entry is missing, empty its `caches/modules-2` again and let Gradle write it from there.
- **Tracker scan**: `scripts/check-trackers.py` reads every class defined in an APK's dex files and matches it against the code signatures of the Exodus Privacy tracker list, stored offline in `tools/trackers/` (see its README).
  Its `--self-test` builds a tiny APK with a planted `com.appsflyer` class and must detect it.
  The debug APK is the meaningful target because R8 renames classes in release builds; both are scanned.
- **Android lint** in every module, warnings as errors, without baselines.
  `config/lint/lint.xml` leaves out one finding in code of others: Bouncy Castle's network client, which the app never uses, has a trust manager that trusts everyone (`TrustAllX509TrustManager`, only in `bcpkix-jdk18on`'s own file).
  A trust manager like it in the app's own code was seen to fail the build (`CustomX509TrustManager`).
- **REUSE**: `scripts/check-reuse.sh` runs `reuse lint` on a hard-linked copy of the tree without build outputs, because `reuse` honors ignore files only inside a version-control checkout.
  Vendored MuPDF is excluded: annotating its 8,000 upstream files would only repeat upstream's own license files without making them more precise.
  The copy holds only the files git would commit (tracked, or new and not ignored), so build outputs and machine-local files such as `local.properties` never reach it.
  What matters for compliance is the list of components actually built into the app: `app/third-party.toml`, checked against the Gradle classpath by the build and against the native build by `scripts/check-licenses.py` (ADR 0030).
  The Exodus list carries a `LicenseRef` describing its source, because its license is not yet confirmed by Exodus Privacy itself.
  The Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle-wrapper.jar`) is Gradle's code under Apache-2.0 and is annotated as such; the first run of the check caught it labeled AGPL by mistake.
- **Reproducible builds** (added with backlog item 13): `scripts/check-reproducible.sh` builds the release APK twice from clean copies at different directory depths, with the Gradle build cache off, and requires identical bytes.
  Native code is compiled with `-ffile-prefix-map=<repository root>/=` for C and C++, so no build path reaches the binaries; the first run of the check caught exactly that leak.
  Dependencies are shared between the two builds, which is safe because their checksums are verified.
  R8 9.5.29 optimizes the same inputs in more than one way (2026-11-30, Phase 1 item 11: a kotlinx.coroutines method got a different parameter type in each of two clean builds), so it runs deterministically: on one thread (`android.r8.threadPoolSize=1` in `gradle.properties`; AGP hands R8 this pool of its own) and with R8's deterministic switch (`-Dcom.android.tools.r8.deterministicdebugging=true` in `org.gradle.jvmargs`).
  Either alone is not enough.
  Measured 2026-12-01, R8 alone in a fresh Gradle daemon each time: with the switch on AGP's default pool, 10 runs gave two different outputs, about half the time each; on one thread without the switch, 6 runs gave the same two; with both, 10 runs gave one.
  A first fix with the switch alone passed four clean builds by chance and failed in the next gate run.
  R8 takes about 30 seconds longer, debug builds merge their dex files on one thread too, and AGP warns on every build that the pool option is experimental (left visible rather than silencing that whole category of warnings).
  Since 2026-12-09 it builds the release app bundle as well, the artifact Google Play gets, and requires both pairs to match (ADR 0032).
- **Google Play listing** (added 2026-12-09, ADR 0032): `scripts/check-store-listing.py` checks the texts in `docs/STORE.md` against Google Play's length limits and for other products' names, the pictures in `store/` against its sizes and its refusal of transparency, and that `docs/PRIVACY.md` and the About screen still make the same privacy promises.
  Its `--self-test` plants each fault (a long title, a brand, a long dash, a missing caption, a transparent or wrongly sized picture, a missing promise or date) and must catch it.
- **Instrumented test results** (`check-all.sh --device`): Gradle reports success when a test process crashes before any test starts, so every module with instrumented tests must have result files without failures; the end-to-end module `:e2e`, whose tests are its main sources, is checked as well (added with Phase 1 item 11, ADR 0017).
  Every emulator connected when the device tests start must have a result file in each of those modules, so one that dies during the run cannot go unnoticed (2026-11-30).
  Benchmarks run one device at a time, and each run clears the last one's files, so the gate sets each device's results aside and checks them all.

## Consequences

- Any new dependency needs a reviewed checksum entry, which makes supply-chain changes visible.
- Formatting and static analysis findings fail the build; style is never argued in review.
- `reuse` and `rsync` are required host tools (`scripts/doctor.sh` checks them).
- Not yet covered: clang-tidy for native code (none of our own yet) and F-Droid's scanner, which is planned with the F-Droid submission work.
