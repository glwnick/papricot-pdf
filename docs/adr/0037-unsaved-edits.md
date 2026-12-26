# ADR 0037: Unsaved edits kept safe

Status: accepted, 2026-12-14 (Phase 2 task 3).

## Context

Edits live in the engine's copy of the document until the reader saves them (ADR 0035, ADR 0036), and nothing is saved into the reader's file unless they ask.
Android may end the app's process whenever it is in the background, the reader may swipe it away, and the engine's process may crash on a hostile page (ADR 0004).
Any of these used to lose every unsaved edit.
`PLAN.md` asks that edits survive process death and crashes, and that the next open offers to restore them; it lists the crash-recovery journals among the data kept on the device.

MuPDF's journal cannot be kept on its own: `saveJournal` writes only the copies an undo needs, and `loadJournal` expects the document as it was after the edits, which MuPDF writes as a snapshot (`pdf_write_snapshot`) that its Java binding does not offer.
Writing the document itself every few edits does not work either: MuPDF treats any write as a save, moving the document's cross-reference offsets and closing its incremental sections, so the session's next real save would be built on a file the reader never got.
An annotation's id is the number of the object that holds it (ADR 0035), which MuPDF gives out in order; an edit made again on the original gets the same number only if everything before it is made again the same way.
MuPDF makes journal steps of its own only to repair a page tree as it loads, which happens when the document opens, before any edit; appearances it works out for drawing go into a local copy outside the journal (`pdf_annot_push_local_xref`), so the steps of undo are the reader's edits.

## Decision

- **The app keeps a log of the edits, not a copy of the document** (`UnsavedEdits` in `:core:storage`, written by the viewer's `DocumentChanges`).
  Every edit, undo and redo that reaches the engine is appended as one step: the edit as the viewer asked for it, with the id the engine gave an annotation it added.
  The log starts with the document's fingerprint (`FileFingerprint`, ADR 0036) and the app's version, and lives in `noBackupFilesDir/unsaved-edits/`, one file per document, named by a hash of its URI.
  Each step is written as soon as the engine made it, in order, on a thread of its own, and flushed to storage; a step cut short by a crash is recognized by its length and checksum and left out.
  An edit is small (an annotation's content, at most `AnnotationContent.MAX_POINTS` points), so this costs about as much as the edit, not as the document.
  Pages inserted from another PDF are the exception: a copy of that file lies beside the log and goes with it (ADR 0067).
- **Restoring replays the log on the original.**
  Undo and redo are worked out first, so only the edits in effect are made again, each as one step that undo takes back.
  An id the engine gave an annotation the first time is mapped to the one it gives now, for later edits of that annotation and for replies to it.
  A save that wrote the document only into private storage, because the reader's file could not be written (ADR 0036), is a step too, and restoring makes it again, so the restored document is read from such a file as before.
  Then the log is written anew with the steps as restored, so later steps refer to the ids the session has now.
- **What the reader sees**: when a document opens with a log whose fingerprint and app version match, the viewer asks "Restore unsaved changes?" with "Discard" and "Restore"; dismissing the question keeps the log for the next open, and a new edit replaces it.
  A log that cannot be replayed (the file changed since, or the log was written by another version of the app, whose engine may number objects differently) is not replayed, since edits made to another file could change the wrong annotations; the reader is told the changes could not be restored, and the log goes.
  An edit the engine refuses while replaying stops the restore; what was restored stays, as unsaved changes, and the reader is told that not every change could be restored.
- **When the log goes**: after a save into the reader's file or a copy (whose next edit starts a new log), after "Discard", and with the document's entry on the recent documents (removing it, clearing the list, turning history off); "Delete all app data" deletes it with everything else (ADR 0031).
  Closing the document without saving or discarding (the reader swiped the app away, Android ended it, the engine stopped) keeps it.
  The recent documents never drop an entry that has a log to make room for others.
- **Privacy**: a log is kept only for a document the history keeps (ADR 0017, ADR 0031): with history off or incognito, nothing is written.
  The log holds annotation content the reader typed, so it stays in `noBackupFilesDir`, outside every backup, like the crash reports; the document's password is never in it, and a restored encrypted document asks for its password as it always does.

## Consequences

- A crash or a killed process loses at most the step being written; reopening the document, from the recent documents or with "Try again" after the engine stopped, offers the edits back.
- Restoring costs as much as making the edits again, plus a save into private storage for each such save in the log; the redo steps the reader had are not restored.
- Every new kind of `DocumentEdit` needs a place in the log's format (`EditLogFormat`); the format has a version, and a log of an unknown version is not replayed.
- Modification dates of restored annotations are the time of the restore.
- Tests: the log's format, the store with torn writes, and the replay rules in JVM tests (`EditLogFormatTest`, `UnsavedEditStoreTest`, `KeptEditsTest`, `EditReplayTest`); the privacy rules on a device (`RecentDocumentsTest`); the viewer's questions, the ids mapped on replay and a save into private storage made again (`UnsavedEditsTest`); undo after another page was drawn in `DocumentEditingContract`; and end to end: edits restored after the engine process stops and after the app is closed from the recent apps, discard and incognito leaving nothing behind (`UnsavedEditsEndToEndTest`).
  Until the annotate tools exist (task 4), the end-to-end test makes its edits through the viewer's own `ShownFile.edit`, and the app's own process is not killed: the activity is closed as swiping it away does.
  Task 4 adds an end-to-end test that makes the edits with the tools and kills the app's process.
