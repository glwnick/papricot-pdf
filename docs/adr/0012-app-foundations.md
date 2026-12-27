# ADR 0012: App foundations: Hilt, Proto DataStore, Room and Navigation Compose

Status: accepted, 2026-11-28.

## Context

The reader features of Phase 1 need what the app did not have yet: settings, a database for recents, positions and bookmarks, and more than one screen.
`PLAN.md` section 5.1 chose the libraries (Hilt, Room, Proto DataStore, Jetpack Compose navigation); their download was approved (2026-11-28).
The app was wired by hand in `PapricotApplication`.

## Decision

- **Hilt** builds the app's objects from one module, `AppModule` in `:app` (`PLAN.md` section 5.2: the app holds the dependency graph): the isolated engine, document sources, the page image factory, the image budget, settings and the database.
  Feature modules use Hilt for their ViewModels (the feature convention plugin applies it); core modules stay free of it, so they remain plain classes that tests create directly.
  Its annotation processor runs for one module at a time: started for several at once in a new Gradle process, it could wait for itself forever.
  Nothing is created eagerly, because the isolated engine process runs the application class too.
- **Settings** live in `:core:settings`: a Protobuf message (`settings.proto`) stored with Proto DataStore in app-private storage, read through `SettingsRepository` as a plain Kotlin `Settings`.
  Every field's zero value is the default the app ships with, so new fields need no migration; a damaged file is replaced by the defaults instead of stopping the app.
- **The database** lives in `:core:storage`: Room, version 1 with the `recent_documents` table that recents and remembered positions (Phase 1 items 11 and 12) need.
  Every version's schema is exported to `core/storage/schemas` and kept; each version change comes with a migration and a test that upgrades the old schema, and a database is never thrown away to make an upgrade work.
- **Navigation** uses Navigation Compose with typed destinations (`HomeDestination`, `ViewerDestination(uri)`), which needs the Kotlin serialization plugin.
  The app starts at home, or directly in the viewer when another app sends a PDF, so going back returns to that app with Android's predictive back animation; from home, back from the viewer returns home.
  Screens change with a 150 ms fade.
- **The viewer's ViewModel belongs to the activity, not to its screen.**
  A document another app sends must start opening in the activity's `onCreate`, before any screen is composed (ADR 0010); a ViewModel owned by the navigation entry exists only once that entry is composed, about 60 to 100 ms later on a cold start.
  Leaving the viewer closes the document, so it holds no engine session or image memory while home is shown; the viewer's destination keeps the document's URI, so the document opens again if Android stopped the app while it was shown.
- **Home** is its own module (`:feature:home`), the start screen moved out of the viewer; recents arrive with item 11.

## Alternatives considered

- **Navigation 3.** Newer, but `PLAN.md` chose Navigation Compose, and two to five screens need nothing it lacks.
- **String routes** instead of typed destinations: they avoid the serialization plugin, but URIs in routes would need escaping by hand, and typos would only fail at run time.
- **Hilt modules in each core module.** Spreads the graph and makes core modules depend on Hilt; one module in the app is easier to see whole.
- **DataStore with Kotlin serialization** instead of Protobuf: one fewer code generator, but `PLAN.md` decided Proto DataStore, and Protobuf's field numbers make schema changes explicit.

## Verification

- All 266 new artifacts (libraries, plugins, the `protoc` compiler and their dependencies) match the SHA-1 checksums their repositories publish; their SHA-256 checksums are in `gradle/verification-metadata.xml`.
- JVM tests for the settings store (defaults, kept across a restart, damaged file); device tests for the database (queries, updates, the exported version-1 schema built by Room's migration helper).
- End-to-end tests: from home through the system picker to the document and back home; from the Files app to the document and back to the Files app.
- No new permission, no tracker found, the release build is reproducible, and the benchmarks pass.

## Consequences

- Gradle's 4 GB heap ran out dexing every module's test APK at once; parallel workers are capped at 4 (`gradle.properties`), which keeps memory for the emulators.
- New settings are fields in `settings.proto`; new tables or columns are a new database version with a migration and its test.
