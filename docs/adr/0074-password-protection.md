# ADR 0074: Password protection

Status: accepted, 2026-12-26.

## Context

Papricot opens documents protected with a password, but could not protect one, change its password or take it away.
A PDF has two passwords: one opens it, and its owner's allows everything, while the file says what a reader without it may do.
Only the encryption is a lock: the permissions are a request that every app honors or not.

A password can hold any character, which is where programs differ: MuPDF takes its write options as a list with commas, its binding hands passwords over in Java's own form of UTF-8, and keyboards write an accented letter as one character or two.

## Decision

- **AES-256 only**, as PDF 2.0 defines it (revision 6), whatever the document had; the file says it is a PDF 2.0 then, which defines that encryption.
  Older kinds stay readable, but nothing new is written with them.
- **The document is written as a new file, like a signed one** (`DocumentSession.protect`, ADR 0061): the open document stays as it was, with its unsaved edits and its undo steps, until the file is written and checked.
  The engine opens what it wrote with both passwords before anyone gets it.
  Then it goes into the reader's file or a copy, and the viewer opens it again at the same place, as its owner.
- **It is always written in full, without what nothing refers to any more**, or the old encryption, and text it was meant to hide, would stay in the file.
- **Only the owner changes the protection of a document that limits its readers.**
  Without the owner's password `protect` refuses and writes nothing.
  Other apps may not ask; this one does what the file says.
- **Passwords are written composed (Unicode's NFC)**, so that an accent is the same however it was typed.
  To open a document three forms are tried: as typed, composed, and prepared roughly as the standard says (SASLprep, NFKC).
  Preparing on writing would make a password weaker without telling, as it takes different characters for the same, and not every reader prepares.
- **At most 127 bytes**, what the standard counts; a longer one is refused rather than cut.
- **The password is typed twice**, and the dialog always says that nobody can recover it.
- **Honest words on limits**: "A request to other apps, which some ignore".
  Four groups are offered, as the eight flags of the file mean little to a reader.
  Reading aloud is never denied, as PDF 2.0 asks.
- **The limits a document has are shown as they are** (`DocumentSecurity.deniedToOthers`), also to its owner, so a new password alone lifts none.
- **Passwords stay in memory**, in the dialog and until the document is open again: not in saved state, unsaved edits, the log or the keyboard's memory.
  A screen Android brings back after it stopped the app has empty fields.
- **The thumbnail of a document goes** once it has a password.

### Around MuPDF

MuPDF stays unmodified; its own C files beside it are linked in with `--wrap`:

- Options are written as the query of an address, in which any byte can be escaped.
- `passwords.c` turns Java's form of characters beyond the first 65,536, such as emoji, into UTF-8.
- `write_document.c` gives the open document its old encryption back, which MuPDF replaces while it writes.
- MuPDF reads with the password given last, and a wrong one leaves it unable to, so `DocumentProtector` gives the first one again after asking for the owner's.

## Alternatives

- **Protecting as a step of editing**, saved with the next save: the password would have to be kept with the unsaved edits, and undoing it means nothing to a reader.
- **Protecting the open document in place**: MuPDF would go on with other keys than the file it reads from has.
- **Certificates instead of passwords**: few readers open such documents, and nobody asked for it.

## Consequences

- A document's signatures break, which the app says first.
- Writing cannot be cancelled once it began.
- If Android stops the app while the system's picker for a copy is open, what was made is gone, and the empty file the picker made stays; the reader is told and types the password again.

## Tests

- `DocumentProtectingContract` on the fake, MuPDF and the isolated engine: unusual passwords, each permission, the owner's rule, and that the session goes on.
- `CorpusProtectionTest` changes every encrypted corpus file whose password is known to AES-256, and protects `smoke.pdf` with each unusual password; `tools/corpus/check-protected.py` opens them with both passwords, and a wrong one, in qpdf, Poppler, PDFium and pdf.js.
- `ProtectionFormTest` and `ProtectDocumentTest` for the dialog; `ProtectDocumentEndToEndTest` protects and frees a document through the app and finds the password neither in its files nor in the log.
