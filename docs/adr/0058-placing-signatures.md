# ADR 0058: Placing handwritten signatures

Status: accepted, 2026-12-25 (Phase 3 task 11).

## Context

A saved signature (ADR 0057) is only useful on a page: in the signature field of a form, or beside a dotted line that no field marks.
Signing is part of filling in a document, so it belongs in Fill & Sign mode, and it must take as few taps as a pen on paper.
What is placed must look the same in every reader, stay small in the file, and remain movable until the signer decides otherwise.

## Decision

- **A signature is a stamp annotation**, `Stamp.Signature` in the engine's API: its picture, a title that other apps and screen readers show, and an optional date as text.
  Stamps are what other apps use for pictures on a page, so they show, move and delete it too.
  Flattening it, from its menu, makes it part of the page.
- **The date is text, not pixels**, drawn below the signature or beside it, whichever is larger in the box (`SignatureLook`), in the font text boxes are written in.
  It is the day's date as the reader's language writes it; where that takes ideographs it is written in numbers, as MuPDF embeds a font whole and a Chinese one adds megabytes to the file.
- **The picture of a dated signature has a second name in the look.**
  MuPDF takes any stamp whose look holds exactly one picture for a picture stamp and draws it again without the rest, so the date would vanish.
  Until 2026-12-27 the picture was in a group instead, which a PDF/A document may not have (ADR 0081).
- **Pictures are compressed when they are placed** (`StampPictures`).
  MuPDF writes the pixels of a picture with a transparent background as they are: a signature of 10 KB made the file 2 MB larger.
- **Two ways in.**
  The Sign button of the mode's top bar places the signature in the middle of the screen, two inches wide, or one for initials; a tap on an empty signature field places it in the field, as large as fits.
  Both open the same sheet with the saved signatures, a new one and the switch for the date, which is remembered.
- **A new signature can be made while signing**, on the screen of ADR 0057, with a switch to keep it, off in incognito.
  The document waits behind that screen, and the signature is placed on the way back.
- **What was placed is selected**, with the frame, the handles and the menu of annotate mode (ADR 0044).
  In Fill & Sign mode only the frame takes the pointer (`CanvasSelecting.onlyFrame`): everywhere else the document scrolls and fields open as before.
  A tap on a stamp selects it again; a tap elsewhere, or Back, gives the selection up.
- **Stamps keep their proportions** when a corner is dragged, in annotate mode too, and have no handles on their sides.
  While they are moved, the page's own pixels are drawn at the new place (`MovedImages`), so what is dragged is what was there.
- **Signature fields take part in moving through the form** (ADR 0052) until they are signed digitally: `FormWidget.isSignable`.
  An empty one never counts as a required field left out, as a handwritten signature over it does not fill it in.

## Consequences

- A handwritten signature proves nothing by itself, and the app says nothing that claims more; digital signatures are the next tasks.
- Kept unsaved edits hold signatures as they hold other stamps (`EditLogFormat` version 10).
- Tested in: `StampsContract` (fake, in process and isolated engine), `StampLookTest` (the date's place, proportions and the size of the file), `InteropFilesTest` with `check-interop.py` (four readers), `SignByHandTest`, `SignatureSheetTest`, and `SignByHandEndToEndTest`, from a new signature to the saved file.
