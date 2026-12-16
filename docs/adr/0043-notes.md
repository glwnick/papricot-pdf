# ADR 0043: Notes

Status: accepted, 2026-12-16 (Phase 2 task 9).

## Context

`PLAN.md` asks for notes on a page that can be read, answered, given a status and deleted, as review tools do.
PDF has one annotation for them: `Text`, drawn as a small icon named by `/Name` (Comment, Key, Note, Help, NewParagraph, Paragraph, Insert).
A reply is a `Text` annotation whose `/IRT` points to the note it answers; a status is a reply with `/State` and `/StateModel` (Review: Accepted, Rejected, Cancelled, Completed, None; Marked: Marked, Unmarked), which review tools hide.
Each may have a `Popup` annotation, the window a reader opens it in, which `/Popup` names.
MuPDF treats every `Text` annotation as "no zoom" and "no rotate" (`pdf_annot_flags`): it draws the appearance it synthesizes, a 16-point square with the icon from open-iconic or Jam, at the top left of the note's rectangle, whatever the rectangle's size.
MuPDF draws a reply where it is on the page like any other annotation, and its `page.annotations` does not list `Popup` annotations.

## Decision

- **The model**: a note is an `AnnotationContent` of kind `Text` with an `icon` (`NoteIcon`, Note when a file names none or one this list does not know) and its text, author and date; a reply also has `inReplyTo`, and a status a `state` (`NoteState`).
  Normalizing (`withNoteNormalized`) keeps an icon on notes only and a state on replies only.
  The app writes a new note 16 points square, as large as MuPDF draws it.
  Icon and state are carried through binder, the edit log (format version 5) and the fake engine.
  `/State` and `/StateModel` are read and written through the annotation's dictionary (ADR 0002).
- **Threads**: `NoteThreads.of` groups a page's replies by the note they come back to through `/IRT`, ordered by date when every reply has one and by page order otherwise; a loop or a missing link makes a reply nobody's.
  Replies with a state are statuses, not replies, and the thread's status is its last review state.
  Replies to annotations other than notes are not shown yet.
- **Writing**: a note is written with the note tool of annotate mode, an entry of `AnnotateTool` (ADR 0038) with its style (icon, color) in the settings as `ToolKind.Note`, a yellow Comment as shipped.
  A tap places it, centered on the tap within the page, and asks for its text; a note without text makes nothing.
  A tap on an existing note opens it instead, whatever tool is chosen: a pointer that comes down on a note is left to it until it drags further than a tap, and then draws from there (`CanvasDrawing.notes`).
- **Windows**: a new note gets a 200 by 100 point `Popup` beside it, to its right when there is room and to its left otherwise, within the page, for readers that open notes in a window.
  Replies and statuses get none, and the engine removes the windows MuPDF made for them from the page's `/Annots`.
- **Replies in the note's look**: a reply is written with the note's rectangle, color, opacity and icon, as MuPDF draws it on the page over the note; a status is written hidden (`/F` hidden), and its text says which state was set by whom.
- **Deleting** a note deletes its whole thread (replies of replies too) as one journal operation (ADR 0035), so one undo brings it back.
  The notice after a deletion offers Undo only while the deletion is still the last change, and is dismissed by any later change.
- **Drawing**: `NoteLook` ports MuPDF's icon appearance (`pdf_write_icon_appearance`) with the glyphs it takes from open-iconic and Jam (`NoteIconPaths`, both MIT), white on fills MuPDF counts as dark, so the note placed while its text is written is drawn as the saved one; `NoteMatchTest` fails when a MuPDF update changes that code.
- **Reading**: `DocumentNotes` keeps the threads of the pages on screen, read again whenever the document's version (`DocumentChanges.steps`, each edit, undo and redo) is newer than theirs, at most 500 notes a page.
  Each note on the page is a button for accessibility services, at least 48 dp to touch, described by its author, text (at most 200 characters), number of replies and status, and opens its thread in a sheet.
- **The sheet** shows the note and its replies with author and date, the status, and lets the reader reply, set a status, edit the text of an entry and delete one, through `NoteCommands`, every change going through `SignatureConsent.startEditing` (ADR 0036).

## Alternatives considered

- **Statuses as fields of the note**: PDF has none; other readers would not see them, and the review history would be lost.
- **Replies placed apart from their note**: MuPDF and other readers that draw replies would show a second icon somewhere else on the page.
- **Keeping the windows MuPDF makes for replies**: readers that open windows would open one per reply over the page.
- **Reading notes after each edit through the redraw hook**: an undo or a change on another page would not reach the notes; the version covers every way a document changes.

## Consequences

- Notes from other editors are read with their icons and threads, and their windows are kept; a note's rectangle is changed only when it is written by the app.
- Logs of unsaved edits from the previous format are not replayed (ADR 0037), as for every change of format.
- The licenses of open-iconic and Jam are listed in the app's licenses (`app/third-party.toml`).

## Tests

- JVM: `PageNotesTest` (threads, order, statuses, loops, reading again by version, pages off screen, `noteAt`, touch areas), `CanvasNotingTest` (where a note is placed, dark fills), `AnnotationContentTest`, `EditLogFormatTest`, `SettingsRepositoryTest`.
- `DocumentEditingContract`: notes, replies and statuses written and read back, and a thread deleted and restored as one, on the fake, MuPDF in process and the isolated engine; `NoteWindowsTest` checks the windows MuPDF writes.
- Devices: `NoteMatchTest` (every icon, a dark fill, opacity and small bounds drawn as MuPDF draws them), `NoteTest` (the description for TalkBack, the thread opened, a reply, a status, a deletion and its undo, a note added with the tool, a note without text, a tap on a note with the tool).
