# ADR 0024: Accessibility

Status: accepted, 2026-12-05 (Phase 1 item 18).

## Context

Phase 1 item 18 asks that people who cannot see the screen, or cannot touch it, read documents as well as everyone else.
TalkBack must read the text of the pages on screen, in reading order, and in the order of the structure tree when the PDF is tagged.
Every screen must work with TalkBack, Switch Access, a keyboard alone and twice the font size, with touch targets of at least 48 dp.
Until now a page was one node in the accessibility tree, "Page 1 of 2", with its links over it.
Changing a selection with the keyboard or with TalkBack was left to this item by ADR 0023.

## Decision

### In the engine

- **A tagged page is read in the order of its structure tree** (`TextLayoutReader`, MuPDF's "structured" text option).
  Authors and their tools put that order there for screen readers, and it is the only way to read sidebars, footnotes and figures where they belong.
  MuPDF segments a page into columns only when it has no structure, so untagged pages keep the column order of ADR 0023.
  The same order serves TalkBack, selection and copying, so what is read is what is copied.
- **A file whose structure MuPDF's binding cannot hand over is read without it** (`StructureNames`).
  The binding passes each structure element's name to Java as a string, and a name that is not modified UTF-8 aborts the whole engine process (`NewStringUTF`), as a veraPDF test file showed.
  Before the first page's text is read, the names of the elements a page can reach (through the parent tree, and up to the root) are read once, as MuPDF prints them with every other byte escaped; if one cannot be passed, the document is read column by column.
  MuPDF stays unmodified (`third_party/README.md`).
- **The corpus test reads the text of every file's first page**, so a crash or a hang there fails the gate like one in rendering.
  Two veraPDF files trip an assertion in MuPDF's ActualText handling; debug builds keep MuPDF's assertions, release builds compile them out, and the code after it stops safely at the end of the string.
  They are listed as known differences with that reason.

### In the viewer

- **While an accessibility service is on, each block of text on the pages on screen is a node of its own** (`PagePassages`), at its place on the page, with its text.
  Lines are joined into sentences, a word hyphenated at a line's end is joined again, and soft hyphens and unknown characters are left out (`Passage`).
  A hyphen at a line's end before a lowercase letter is taken as one that divides a word, the far more common case: a compound broken at its own hyphen, such as "self-evident", is read without it, and copied text keeps it.
  The text is read like the links, once the view is drawn and has rested for a moment, from the same cache selection uses, so it never competes with rendering.
  Without an accessibility service, nothing is read.
- **Each page is a traversal group, after the one before it**: TalkBack reads "Page 1 of 2", then the page's passages in the engine's order, with each link right after the passage it is in, then the next page.
  The order is given explicitly (`traversalIndex`): Compose's own order, by place on the screen, would mix two columns line by line.
- **TalkBack moves through a passage by letter, word and line; each passage offers "Select text"**, which selects it with the same selection and menu a long press gives, also for Switch Access and Voice Access.
  Compose lets TalkBack's selection mode extend a selection only in editable text, and marking the pages as edit fields would make TalkBack call them that; the passage's own selection action (`setSelection`) still serves services that set a selection directly, and reports the selection back (`textSelectionRange`).
- **Shift with the arrow keys changes the selection, as in any text**: Left and Right by a letter, with Ctrl by a word, Up and Down by a line, over pages; the end that moves comes into view (`TextSelection.moveEnd`).
  Right is forward in reading order, also in right-to-left text.
- **Compose hands TalkBack the reading order only while a screen reader runs**, not for the test's own accessibility connection, so the device test checks the order Compose sorts by (traversal groups and indices) rather than the links between the nodes.
- **A button with the keyboard's focus has a 2 dp ring in `primary` just outside it** (`focusRing` in `:core:ui`), as links and the canvas already had a line of their own.
  Material marks focus with a faint tint only: on the filled "Open PDF" button, focused and unfocused differ by 1.25:1 in contrast, where WCAG 2.2 asks 3:1 of a focus mark.
  The app's buttons with text are thin wrappers in `:core:ui` (`FilledButton`, `TonalButton`, `PlainButton`), 48 dp tall so that the ring follows the button rather than the touch room Material adds around a 40 dp one; an architecture rule keeps Material's own buttons out of the features.
  A stronger tint was the alternative: at 3:1 it would wash out the button's own color.
- **Accessibility checks run in every Compose UI test** (Accessibility Test Framework through `androidx.compose.ui:ui-test-junit4-accessibility`): touch targets, contrast, labels and other problems Google's checks find fail the test.

## Alternatives considered

- MuPDF's own structure walk of the whole document (`fz_run_document_structure`): it gives the tree without the text's places, and reads the whole document at once.
- Reading the structure tree ourselves and matching marked content to characters: much more code, for the order MuPDF already gives.
- One node per page with all its text: TalkBack would read a page in one breath, with no way to stop in it, move by paragraph or touch a part of it.
- One node per line: closer to the page, but a paragraph would be read as broken pieces, and hyphenated words as two.
- Reading the text of every page shown, also without an accessibility service: more work for the engine on every scroll, for nobody.
- Fixing the binding's strings in MuPDF itself: the vendored source stays unmodified; the issue belongs upstream.

## Consequences

- Tagged files with wrong structure are read in their wrong order, as other screen readers read them.
- Text in images, such as scanned pages, has nothing to read until text recognition comes (Phase 5); TalkBack says only the page number there.
- Reading the structure names costs one walk of the parent tree per tagged document, on the first text read.
- TalkBack's own gestures are checked by hand on a real phone at the phase checkpoints; the emulators have no TalkBack, and the tests drive the same accessibility actions TalkBack sends.

## Verification

- `DocumentEngineContract`: a tagged page (`tagged.pdf`, `tools/fixtures/make_tagged.py`) whose structure order differs from both its layout and its content stream, on the fake, the real engine and the engine across processes.
- `CorpusEngineTest`: the first page's text of all 3,866 corpus files, without a crash or a hang.
- JVM: `StructureNamesTest` (which names can be passed), `PageTextTest` (passages, keys by letter, word and line), `TextSelectionTest` (keys over pages and past the other end).
- `PageTextAccessibilityTest` on devices, through the accessibility tree TalkBack reads: two columns with a link read in order, moving by words, a selection set by a service, "Select text".
- Accessibility checks in every Compose UI test of the app, Home and the viewer, enforced by an architecture rule (`ArchitectureTest.composeUiTestsCheckAccessibility`): a file that creates a Compose rule, however it is imported, turns the checks on first thing in a `@Before` function.
  It failed on a test that turned them on in a `@Test` instead.
  A test with a 10 dp button without a name failed on both problems, so the checks do run.
  They found one problem in a test, none in the app: the tests that stand in for a wide window on a phone centred it, which put the search field's name off screen; `TestWindow` now places such a window from the screen's start.
- The focus ring: `HomeScreenTest` gives a button the keyboard's focus with the Tab key and finds the ring's color beside it, and fails without the ring; `ArchitectureTest.buttonsShowWhenTheyHaveTheKeyboardsFocus` failed on a Material button in a feature, imported by name, through a wildcard import, or by its full name.
- By hand on the phone emulator, with the keyboard alone and twice the font size, in light and dark: Home, the system's file picker, a document, its bars and menu, "Go to page", the password prompt.
  That is where the faint focus mark was found; TalkBack and Switch Access are checked by hand on a real phone.
