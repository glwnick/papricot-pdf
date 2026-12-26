# ADR 0063: Documents other apps only lend

Status: accepted, 2026-12-26.

## Context

A document opened from another app, such as a messenger, comes with a permission to read it that Android ends when the reader leaves the document.
The app asks to keep the permission (ADR 0017), but only the sender can allow that, and many do not.
Such a document went on the recent documents like any other, and tapping it there said "“name” is no longer available", though the file was still in the other app.

## Decision

- **Said on opening**: once a lent document shows and is on the recent documents, a notice says that it may not open again later, with "Save a copy" (docs/adr/0036-saving.md).
  The copy becomes the document shown, and the app keeps access to it, as the reader made it with the system picker.
  The notice comes after what there is to say about the document itself (repaired, signed, a form), goes by itself, when a copy is saved, or when the reader starts searching or editing, and does not come back when the screen is recreated.
  With history off or incognito nothing is said, as the document is not on the list.
- **What counts as lent** (`UriPermissions.isLent`): the app holds a permission for the document now, but none that lasts.
  A document read without any permission, such as the app's own or one open to every app, is not lent.
- **Said on home**: `DocumentAvailability.accessTo` tells a document the app may not read any more from one its provider no longer knows.
  The first says "Access to “name” has ended. Open it again from the app it came from."; the second is still "no longer available".
  Android also ends the permission for a picked file once it is deleted, so the message does not claim that the file still exists.
- **Not chosen**: copying every such document into the app's storage would let it open again, but takes its size again (hundreds of megabytes for a service manual) and duplicates private documents without asking.
  Leaving lent documents off the list would lose the reader's place and the way to know where a document came from.
- **Messages with large text**: from a text size of 150%, a snackbar's buttons go below its text (`MessageHost` in `:core:ui`), as they squeezed it into a tall column over half the page.

## Verification

- `LentDocumentEndToEndTest` (`:e2e`), with `LendingProvider` as the other app: the message on home, a copy saved from the notice that opens again after the app was stopped, and no notice for a picked document.
  The first failed before the change, on Android 9 and 17.
- `LentNoticeTest`: dismissing, recreating the screen, searching, and a repaired document's notice first.
- `RecentDocumentsTest`, `ContentDocumentSourcesTest` and `HomeViewModelTest`: what is lent, and the three answers about access.
- Screenshots: light, dark, right to left, 200% text, tablet, Android 9.
