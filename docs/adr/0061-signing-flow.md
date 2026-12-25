<!--
SPDX-FileCopyrightText: 2026 The Papricot Authors
SPDX-License-Identifier: AGPL-3.0-or-later
-->

# 0061. Signing a document with a certificate

- Status: accepted
- Date: 2026-12-25

## Context

The engine signs (ADR 0059) and the app has certificates (ADR 0060); people must get from a document to a signed one.
Other apps make this long: a wizard with a page for each choice, and a signature that lands in the file before one has seen it.
A digital signature covers the file as it is saved, so it also decides what happens to unsaved changes, and unlike anything else in the app it cannot be taken back by undo.

## Decision

**One way in for both kinds of signature.**
A tap on a signature field, or Sign in the bar of Fill & Sign, opens the sheet of saved signatures (ADR 0058), whose last row is "Sign with a certificate".
Signing by hand has no step more than before, and nobody has to know the difference before starting.

**A place, then one screen.**
A signature field is a place already and goes straight to the signing screen.
Elsewhere the reader drags a box on the page, or presses "Place here" for one in the middle of the screen, which is also the way for whoever uses TalkBack or a keyboard.
A box too small to read grows around its middle to 72 by 28 points.
The box being asked for stays when the screen turns.
A document certified by its author is signed only in its own fields, or not at all if the certification allows no changes; the row is then not there.

**The signing screen shows the signature as it will be.**
The preview is drawn by the engine with the code that signs (`previewSignature`), in the size of the field or box, so it cannot differ from the result.
Below it are the certificate, chosen already if there is one that counts now, an optional handwritten signature from the vault, a reason and a location.
Expired certificates are in the list, and say so, but cannot be chosen.
A field with no size gets an invisible signature, and the screen says that instead of a preview.

**"Sign a copy" is the main button, "Sign this file" the other.**
The copy leaves the reader an unsigned original, as a signed file is spoiled for further editing.
The second is there only where the file can be written.

**Unsaved changes are saved with the signature.**
The screen says so above the buttons, and pressing one is the answer; a dialog before the screen would ask about something the reader has not decided yet.
A document that can only be saved in full and is signed already first asks what any such save asks (ADR 0036).

**Nothing is written before the signature exists.**
The document is signed into a file in private storage first; only then is a place for the copy asked for or the original replaced, by the same careful way as a save.
A key that refuses, a full disk or a picker left with Back leaves no empty file behind and the original as it was.
The file in private storage goes as soon as the screen does.

**The signed document then takes the place of the one shown**, at the same page, opened again from the file: what the reader sees is what was signed.
For a document with a password this asks for it again, as the app never keeps one.

## Consequences

- `DocumentToSign` in `:core:signing` is all the signing screen knows of the document, so `:feature:sign` and `:feature:viewer` stay apart; the app puts them together.
- A saved copy replaces the document shown, so the app's back stack must follow it: `SavedCopies` tells where a document is now, and a screen made again shows the copy (`SavedCopyEndToEndTest`).
- After Android stopped the app on the signing screen, it returns to the viewer: the unsigned file in private storage and the choices are gone, and signing starts over.
- `SignFormEndToEndTest` and `CertificatesEndToEndTest` sign through these screens, and `tools/interop/check-signed.py` has pdfsig and pyHanko validate the copies.
