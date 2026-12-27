# Releases

Every bundle uploaded to Google Play, with the commit it was built from and its SHA-256, as `scripts/build-release.sh` prints them (`docs/adr/0032-play-release.md`).
The commit is the source of that build, which the AGPL asks that users can get.

| Version | Version code | Date | Track | Commit | Bundle SHA-256 |
|---|---|---|---|---|---|
| 0.2.0 | 3 | 2026-12-12 | Closed testing | `dfcd689e3dde87dfb70246cf5b36bc750683dd0c` | `415e709b290465ffd8a07d0ebc8a4041549fcca4c8b36054788b2d0c7a7ee33d` |

Version code 1 (0.1.0) was uploaded before this repository was published, from a commit of its earlier private history that was not recorded here; the first public commit, `6016831`, has the source as it stood when the repository was published.
Version code 2 (0.1.1) was built but never uploaded.

## Release notes

The "What's new" text for each version, as entered in the Play Console (at most 500 characters).

### 1.0.0

- Organize pages: move, turn, delete, insert and extract them, merge PDFs and pictures, and split documents.
- Redact text and pictures for good, and remove hidden data.
- Write on pages, compress, set passwords, and turn pictures into PDFs and back.
- Text, notes and stamps can be placed with a keyboard, TalkBack or Switch Access.
- Better search in Arabic and vertical text, printing just as shown, and many fixes to saving and undo.

### 0.3.5

- Fill in PDF forms: text, checkboxes, lists and dates, with the form's own calculations and a check for missing fields.
- Sign documents: draw, type or photograph your signature and place it on the page. You can lock saved signatures with your fingerprint, face or screen lock.
- Sign digitally with a certificate, and check who signed a document and whether it was changed since.

### 0.3.0

- Annotate your PDFs: draw with a pen or highlighter (with stylus pressure and palm rejection), mark text, add shapes, text boxes, notes with replies and stamps.
- Select, move, resize, recolor and erase what you added, and find it all in the annotation list.
- Save into the file or as a copy; other PDF apps show your annotations, and edits not saved yet are kept if the app closes.

### 0.2.1

- The app is now called Papricot PDF, so it is easy to tell what it is on your home screen.

### 0.2.0

- While you scroll, the page you are on and the number of pages show beside the scroll bar, and hide with it.
