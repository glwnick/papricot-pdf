# Architecture

How the app is put together, for someone about to change it.
[PLAN.md](PLAN.md) says what is built and why, and the decisions behind each part are in [docs/adr](docs/adr), which this page points to.

## The app in one picture

```
 Main process                                        Isolated engine process
 +---------------------------------------------+    +----------------------------------+
 | :app            activity, navigation, Hilt  |    | EngineService                    |
 | :feature:*      screens and ViewModels      |    | :core:engine-mupdf               |
 | :core:ui        design system               |    |   MuPdfDocumentEngine            |
 | :core:storage   files, history, vault       |    | :third_party:mupdf-android       |
 | :core:settings  preferences                 |    |   MuPDF (C), its Java bindings,  |
 | :core:signing   certificates, signatures    |    |   and the app's own C files      |
 | :core:engine-ipc  RemoteDocumentEngine -----+--->|                                  |
 +---------------------------------------------+    +----------------------------------+
                     AIDL, file descriptors, shared memory
```

A PDF comes from anywhere and is read by a large C library, so it is never opened in the process that holds the reader's files and settings.
The engine process is an Android isolated process: it has no permissions, no storage and no network, and sees only the open files it is handed ([ADR 0004](docs/adr/0004-isolated-engine-process.md)).
The app has no permission to use the network at all, which the build enforces (`app/permissions-allowlist.txt`).

## Modules

| Module | What it holds |
|---|---|
| `:app` | The activity, navigation (`PapricotNavigation.kt`), the one Hilt module, the manifest |
| `:core:model` | Plain Kotlin types: pages, rectangles, annotations, fields, text layouts |
| `:core:engine-api` | The engine's interfaces, `DocumentEngine` and `DocumentSession`, with every edit as a `DocumentEdit` |
| `:core:engine-mupdf` | Their implementation with MuPDF; the only module that knows MuPDF exists |
| `:core:engine-ipc` | The same interfaces across processes: AIDL, parcels, shared memory, restarting an engine that stopped |
| `:core:storage` | Files through the Storage Access Framework, saving, recent documents (Room), unsaved edits, the signature vault, fonts, pictures |
| `:core:settings` | Preferences (Proto DataStore) |
| `:core:signing` | Certificates, making and checking digital signatures (BouncyCastle) |
| `:core:ui` | Theme, icons, dialogs, buttons, side panels |
| `:core:testing` | Fakes, the contracts every engine must pass, documents for tests |
| `:feature:home` | Recent documents and the ways to open one |
| `:feature:viewer` | The document: canvas, search, annotating, forms, organizing pages, tools of an open document |
| `:feature:organize` | New documents made of several files or pictures |
| `:feature:sign` | Saved signatures, certificates, the steps of signing |
| `:feature:tools` | The list of tools |
| `:feature:settings` | Settings, fonts, licenses, crash reports |
| `:core:fonts` | The fonts shipped for text people add |
| `:third_party:mupdf-android` | Builds MuPDF, unmodified, with the app's own C files next to it ([README](third_party/README.md)) |
| `:benchmark:*`, `:e2e` | Benchmarks, and tests that drive the app from outside its process |
| `:tools:architecture-tests` | Tests of these rules |

`:feature:scan` and `:feature:ocr` are empty until scanning and text recognition are built.
`:core:rendering`, `:feature:annotate`, `:feature:edit` and `:feature:forms` are empty too: what the plan had for them became part of the viewer, as it all happens on the open document.

Rules the build enforces:

- Features depend on `:core:*` only, never on each other; `:app` joins them.
- Only `:core:engine-mupdf` may use MuPDF.
- Core modules know nothing of Hilt.

## From a file to the screen

1. A document arrives as a URI, from the system picker, another app or the recent list.
   `:core:storage` opens it, and every call to another app's provider goes through `askProvider`, since those can fail in any way ([ADR 0019](docs/adr/0019-more-ways-in.md)).
2. `RemoteDocumentEngine` hands its file descriptor to the engine process, which opens it, repairs it if it is damaged, and answers with a `DocumentSession` ([ADR 0003](docs/adr/0003-engine-api.md)).
3. The canvas places all pages in one plane (`DocumentLayout`), with a camera over it.
   A planner decides which pages and tiles are needed, the visible ones first, and cancels what is needed no more ([ADR 0009](docs/adr/0009-document-canvas.md)).
4. The engine draws each into shared memory, from a display list it keeps for the page; the app shows it as a hardware bitmap.
   Reading modes are a color matrix applied while drawing, so no page is rendered again for them ([ADR 0025](docs/adr/0025-reading-modes.md)).
5. What lies over the pages, such as selections, search marks and handles, is drawn by Compose, in the coordinates of the pages.

## Editing

Every change is a `DocumentEdit`, sent to the engine and made as one named step of MuPDF's journal, which gives undo and redo without a limit ([ADR 0035](docs/adr/0035-editing-in-the-engine.md)).
The answer says which areas of which pages changed, and only those are drawn again ([ADR 0048](docs/adr/0048-editing-performance.md)), and which page is where, when pages moved ([ADR 0065](docs/adr/0065-following-pages.md)).
Edits, undos and saves take turns in `DocumentChanges`.

The app also writes each step to its private storage, so that edits not yet saved survive the app being stopped: they are made again, on the same file, when it opens the next time ([ADR 0037](docs/adr/0037-unsaved-edits.md)).

Two kinds of tools change a document:

- **Edits**, such as deleting a page or marking text, which can be undone and wait for a save.
- **Rewrites**, such as compressing or protecting, which write a new file from the document, check it and save it at once ([ADR 0077](docs/adr/0077-tools-together.md)).

## Saving

Saving must never lose a document ([ADR 0036](docs/adr/0036-saving.md)):

1. The engine writes a new file in the app's private storage: only the changes where that is possible, which keeps digital signatures valid, or the whole document where nothing old may stay, as after a redaction.
2. It opens that file again and checks that every page is there.
3. The app looks whether the original changed meanwhile, and asks if it did.
4. Only then is the original replaced; if that fails, the new file is kept and offered as a copy.

## What is kept on the device

Everything is in the app's private storage, and "Delete all app data" in the settings removes it: recent documents with their thumbnails, places and bookmarks, unsaved edits, settings, signatures (sealed with a key of the Android Keystore), certificates (in the Keystore), fonts and crash reports.
Passwords of documents are never kept.
[docs/PRIVACY.md](docs/PRIVACY.md) is the promise, and [ADR 0031](docs/adr/0031-privacy-controls.md) how it is kept.

## Where to start

- A new kind of edit: a class in `:core:engine-api`, its part in `:core:engine-mupdf`, its parcel in `:core:engine-ipc`, its entry in the edit log, the fake's version, and a test in the contract all three share.
- A new tool: an entry of `Tool` in `:core:ui` and its branch in `ToolCommands` ([ADR 0073](docs/adr/0073-tools-and-document-details.md)).
- A new setting: a field in `core/settings/src/main/proto/settings.proto`, where zero means the default.
- How it is tested: [docs/testing.md](docs/testing.md).
