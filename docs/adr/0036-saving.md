# ADR 0036: Saving

Status: accepted, 2026-12-13 (Phase 2 task 2).

## Context

Edits live in the engine's copy of the document (ADR 0035) until the reader saves them into their file.
Saving is the one place where Papricot writes into a file it does not own, and `PLAN.md` holds it to one rule: saving must never lose or corrupt data.
The file belongs to another app's provider (the Storage Access Framework, ADR 0019), which may be slow, may fail half way, may not allow writing at all, and may be changed by another app while the document is open.
The engine runs in an isolated process that can open nothing by itself and may be stopped at any moment (ADR 0004).

MuPDF writes a document to any seekable stream (`PDFDocument.save(SeekableInputOutputStream, options)`).
With `incremental`, it first copies the original bytes into the stream (it reads them back to compare when the stream already holds them) and appends only what changed, which is fast on large files and keeps signatures valid for the part they sign; it refuses that for a file it repaired or redacted (`canBeSavedIncrementally`).
Without it, it writes the whole file again, keeping the encryption with `encrypt=keep`.
After a save, the document object still reads from the old file, so MuPDF's own state no longer matches the bytes the reader now has.
MuPDF also reads files with bytes before their `%PDF-` header, but its stream writer (`pdf_write_document`) does not allow for them when it appends: unlike `pdf_save_document`, which writes to a path, it leaves the offset of those bytes at 0, so the appended cross-reference section points beside its objects and the written file needs repair.

## Decision

- **The engine writes into a file the app gives it, checks it, and continues on it** (`DocumentSaving.save` in `:core:engine-api`, part of `DocumentSession`).
  The app passes an empty private file, open for reading and writing (`WritableDocumentFile`; through binder, its descriptor).
  The engine writes incrementally where MuPDF allows it and the file has nothing before its header, else in full, then opens what it wrote as a new document and checks it: it parses, it has the same number of pages, and every annotation on every page edited since the last save is there as the session has it.
  A file written in full is without the objects nothing refers to, or a comment deleted before would stay in it unseen.
  A document with a page that cannot be read at all is never written in full: MuPDF would drop the page's object for good, and an older copy or another program may still have a use for it.
  Only then does the session continue on the new document, dropping the old one, so what the engine reads is byte for byte what the reader has; a check that fails leaves the session as it was and reports the file as damaged.
  MuPDF takes a document it wrote for saved, and would leave the edits out of the next file.
  `write_document.c`, linked into MuPDF's library with `--wrap`, keeps the document as unsaved as it was, so a save that failed can be made again, and a document can be written for signing while it stays open (ADR 0059).
  The engine keeps the password of an encrypted document in memory for as long as the session is open, to open the written file; it is never written anywhere (`PLAN.md`: document passwords are never persisted).
  MuPDF's journal belongs to one document object, so undo and redo start again after a save, as in many mobile editors.
- **The app writes the original only from a checked file** (`DocumentFiles` in `:core:storage`, which names documents by their URIs as text like the recent documents do, driven by the viewer's `DocumentChanges`).
  1. The new file is written into `noBackupFilesDir/saving/`, under a name of its own, which is kept until the save is complete.
     A file the engine could not write is closed and removed whatever stopped it, and the names start with one prefix per process, so the app removes those of an earlier process (one Android stopped while a save waited) when it starts.
  2. When the document opens, the app notes its original's size, its last change time when the provider gives one, and a hash of its first and last 64 KiB (`FileFingerprint`); before writing, it reads them again, and if anything differs, another app changed the file: nothing is written, and the reader is offered "Save a copy".
  3. It then opens the original with mode `"rwt"` through `askProvider`, streams the checked file into it, flushes it to storage where the provider gives a real file, and reads it back to compare its SHA-256 with the checked file's.
  4. Only when they match is the private file's name removed; the engine still holds it open, until the session closes or the next save replaces the document it reads (the app's side lets go of its descriptor once the isolated engine has its own).
  5. On any failure the private file is kept, and the reader is offered "Try again" and "Save a copy"; its bytes are complete, so a failure while the original was being written loses nothing the reader had.
- **"Save a copy" is "save as"**: the checked file is written into a new document the reader creates with the system picker (`ActivityResultContracts.CreateDocument`), checked the same way, and the copy becomes the open document, on the recent documents, with its own place.
  A document the app has no permission to write (most attachments and documents shared by other apps) offers only "Save a copy" from the start; the write permission is kept with the read permission for recent documents, where the provider grants it.
  The permission decides, not the provider's `FLAG_SUPPORTS_WRITE`: Android's media documents provider, which the system picker gives for files in Downloads on recent versions, takes writes without setting it.
  A provider that grants the permission but refuses the write fails when the file is opened for writing, before anything changes, and the reader is offered "Save a copy".
- **Edits and saves take turns** (`DocumentChanges`): each edit, undo, redo, save and restore of kept edits waits for the one before, so the engine, the kept edits (ADR 0037) and the reader's file see them in one order, and an edit made while a save is on its way is made after it and kept.
  "Undo" offered after a change takes it back only if it is still the last one, decided in the same turn.
  An edit a damaged page cannot take is refused, the reader is told which page, and editing goes on.
- **Nothing is saved unless the reader asks.** Leaving a document with unsaved changes (back, "Open another", another document sent by an app) asks: save, discard, or keep editing.
  There is no autosave into the reader's file; task 3 keeps unsaved edits safe in private storage instead.
- **Signatures**: a signed document that cannot be saved incrementally warns before its first edit that saving will break the signatures; one that can be saved incrementally keeps them valid and asks nothing.
  The engine says so when the document opens (`DocumentInfo.savedInFull`: it was repaired, or has bytes before its header) and the viewer asks when that is set and one of its signature fields is signed (`signedCount`).
  Every way into editing goes through `SignatureConsent.startEditing` in the viewer, which asks once per opened document ("Edit a signed document?"); an edit before the reader accepted is refused, so no tool can skip the question.
  MuPDF may also find damage later, while reading a page, and repair the document then; from that moment it saves in full.
  It may not do so while it writes a document with edits, as a repair reads the file anew and drops them all: writing in full reads every object, and an unreadable one that no page reaches set that off (`write_document.c`, `DanglingReferencesTest`).
  So every `EditState` says whether a save now writes in full (`savesInFull`), and before saving a signed document whose reader was not asked yet, the viewer asks the engine and, if so, asks the reader first ("Save a signed document?") and makes the same save again once they accept.
- **Printing** sends the original file only while the document has never been edited in this viewer; after an edit it prints the pages as drawn (ADR 0028).

## Consequences

- A save reads the original twice (the fingerprint and the read back) and writes it once; the save benchmark (`EngineBenchmark.saveOneAnnotationIntoLargeDocument` in `:benchmark:engine`) measures the engine's part on the 1,000-page document, and the app's part grows with the file's size.
- A provider that keeps an older version of the file open elsewhere is not our concern: the reader's file has the new bytes, checked after writing.
- Fault injection covers each failure: the engine stopped during a save, a provider failing half way through the write, a full disk (a private file that refuses every write, since Android lets no app open `/dev/full`), and the file changed by another app; in each, the original is unchanged or the complete new file is kept.
- The corpus round trip (`CorpusEngineTest`) adds a square to page 1 of every corpus file that opens and saves it; a file qpdf finds valid must save, and every save must be as incremental as `savesInFull` said.
  `tools/corpus/check-saved.py` pulls what each device wrote and checks it with `roundtrip.py --annotated`: no worse in qpdf (an error the original has may stay, as appending keeps the original's bytes, but no new one), the same pages rendering the same in Poppler and Ghostscript with annotations hidden, and page 1 listing exactly one annotation more.
  Since `docs/adr/0047-interoperability.md`, PDFium and pdf.js render too, and every annotation of the original must stay unchanged.
  A square, because MuPDF gives a note a pop-up annotation as well.
  Explained differences are listed in `tools/corpus/roundtrip-known-differences.tsv`; they are damaged files that MuPDF repairs and other readers read otherwise.
