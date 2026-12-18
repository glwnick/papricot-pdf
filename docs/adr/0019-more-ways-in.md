# ADR 0019: Files from other apps, and damaged files

Status: accepted, 2026-12-03 (Phase 1 item 13).

## Context

Phase 1 item 13 asks that PDFs open from the share sheet and from "edit" requests as they do from "view" requests, from any document provider, and that a file MuPDF had to repair says so calmly.

## Decision

- **Requests**: the one activity answers `VIEW`, `EDIT` and `SEND` for `application/pdf`.
  All three open the file in the viewer, and back returns to the app that sent it.
  A share without a file, or with extras only the sender can read, shows home; nothing another app sends may stop this app.
  Several files shared at once (`SEND_MULTIPLE`) are not offered, as the viewer shows one document.
- **Providers**: a document's provider is another app's code, and its exceptions come back to the caller.
  Only I/O and security errors were expected before, so a provider that threw anything else for a file it no longer had stopped the app.
  `askProvider` now turns them into a read error, which the viewer shows with "Try again".
  Files are opened as asset file descriptors: a provider may state the file's length or serve a part of a larger file, which failed before.
  A whole regular file is still used directly; a stream or a part is copied privately first.
  The private copy loses its name before anything is written to it, so nothing is left behind if Android stops the app half way, and the copy ends as soon as the user leaves.
- **Names** come from the provider's display name, read in one place for the viewer and the history (`documentName`), and the link's last part only when there is none.
  Android 9's media store has no display name for a file that is not music, a picture or a video, so a PDF linked through it (`content://media/external/file/49`, as file managers of that time share them) was called "49": for the media store, the name is its title (the file name without its extension) with the extension of the document's type (added 2026-12-18).
- **Repaired files**: `DocumentInfo.repaired` says whether the engine had to repair the file to open it.
  It is read once, with the page count, so it costs the open nothing and no call was added to the session.
  The viewer tells the reader in a snackbar once the first view is drawn, each time such a file is opened, and not again after a rotation once it went.
  The repair happens in memory; the file is never changed.

## Measured on the corpus

A survey of the 3,866 corpus files, with MuPDF in process:

- Of the 3,091 files qpdf finds valid, 4 are repaired; all 4 break the format of the cross-reference table on purpose, which qpdf tolerates.
- Of the 103 files MuPDF repairs in all, it has repaired 97 by the time the document is open.
  The other 6 are repaired only when a page is loaded or rendered, and say nothing.
  A later question to the session would find them, at the price of another call for every document; not worth it for 6 files broken on purpose.

## Verification

- Engine contract, on the fake and on MuPDF in process and across processes: the damaged copy of `smoke.pdf` (`tools/fixtures/make_damaged.py`) is repaired and reads like the original; intact files are not reported as repaired.
- `CorpusEngineTest`: no valid file is reported as repaired, except the four listed, and six files with missing or wrong cross-reference data are.
- `ContentDocumentSourcesTest` with `OddDocumentsProvider`: a stream, a stated length, a part of a file, and a provider that throws; both new tests failed before the change.
- `MediaStoreNameTest` (`:e2e`, Android 9): a PDF opened through a media store link shows its file name in the viewer and in the recent documents; it failed before the change.
- `OpenFromFilesAppTest`: a user shares a PDF from the system Files app, through the share sheet, and sees page 1; `SentDocumentsTest`: which requests the app answers, editing, and shares without a file.
  Without the intent filters they fail.
- `RepairNoticeTest` and screenshots: light, dark, 200% text, right to left, landscape, tablet, Android 9.
