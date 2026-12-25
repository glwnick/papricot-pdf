# ADR 0053: Form scripts

Status: accepted, 2026-12-23 (Phase 3 task 6).

## Context

Forms carry JavaScript that checks what is typed, writes it in a format, and calculates fields from others.
MuPDF runs it with MuJS and brings Acrobat's helper functions (`AFNumber_Format`, `AFSimple_Calculate`, `AFDate_KeystrokeEx` and the rest), which nearly all scripts of the corpus's real forms use.
A script is code from a stranger: it must reach nothing outside its document, never pose as the app, and never keep the app or the engine busy.

What MuPDF gives, read from its source:

- A script runs at most ten million instructions and in 100 MB; past that, or on an error, MuPDF swallows the failure and goes on.
- A script that prints, runs a menu item, opens an address or sends mail raises an event the Java binding does not know, which fails the script right there: nothing happens, and nobody can tell that it tried.
- `app.response`, submitting a form and anything of files or the network do not exist.
- `app.alert` waits for its answer inside the native call, under the document's lock.
- What the calculations change is not reported.

## Decision

- **Scripts run only inside the isolated engine, only while a field is filled, and only if the reader leaves them on** ("Checks and calculations" in Settings, on by default).
  `DocumentEditing.edit` takes `FormScripts.Off` or `On`; opening, reading and drawing a document never switch them on.
  The first fill that needs them switches them on inside its own operation, so what a document's own scripts change as they load belongs to that step and is undone with it.
  A form without field actions never switches them on.
- **A fill and everything its scripts change is one step.**
  The engine compares every field of the form before and after (`FormStates`, read once per fill since ADR 0056) and reports each changed widget's area on its page, so the viewer draws totals on other pages again; the pages are brought up to date inside the operation.
- **The engine never waits for the reader.**
  A question (`app.alert` with a choice) ends the fill without a step, and is returned in `ScriptOutcome`; the app asks, and fills in again with the answer in `FormScripts.On.answers`.
  A fill therefore keeps no state between calls, holds no lock while the reader thinks, and a crash or a rotation in between loses nothing.
  At most five questions are asked for one fill.
- **The document's words are shown as the document's** (`FormScriptDialogs`): under "Message from this document" or "Question from this document", in their own text direction, at most five messages of 2,000 characters for one fill, one dialog at a time.
  A script's own title is not shown.
- **A value the form refuses is never lost.**
  The dialog says what the field takes (a number, a date in its pattern) or what the form said, and offers to edit what was typed or discard it.
  Clearing a field is always allowed, although MuPDF's helper functions refuse an empty number or date.
- **Scripts that take too long are given up** (`ScriptRunner`): once a fill's scripts ran for five seconds, or failed as a whole, they no longer run in this document while it is open, the value is written without them, and the reader is told once.
  A fill still running after 15 seconds stops the engine's process (`ScriptWatchdog`), which starts again as after any crash.
  The time counts from when the fill has the document to itself, not while it waits for a page being read.
  MuJS alone is not enough: its limit is for one script, and a form may have thousands.
- **The edit log keeps the answers, not the results**: a kept fill is made again with the same answers after a crash, and asks nothing.

## Alternatives

- Showing dialogs from inside the native call, as MuPDF's viewer does: the document stays locked while the dialog shows, so pages cannot be drawn, and a reader who leaves the app keeps the engine hanging.
- Running calculations when a document opens, as Acrobat does: it would change a document nobody has edited, and run a stranger's code before the reader does anything.

## Consequences

- `FormScriptsContract` (15 cases on `scripts.pdf`, `tools/fixtures/make_scripts.py`) runs on MuPDF in process and in the isolated engine; the fake runs no scripts, and tests of the viewer give it what a script would have said.
- `HostileScriptsTest` runs 18 kinds of runaway script as each kind of action, and thousands of endless calculations: at worst the engine's process stops, and the next document opens.
- `CorpusFormScriptsTest` fills every form of the corpus, once with values no field expects and once with fitting ones.
  `tools/interop/check-scripts.py` then fills the same values into pdf.js, with its scripts running, and requires every field of the two forms that calculate to hold the same: 812 fields.
- A form cannot say that it wanted to print or open an address, so the app cannot explain it: the script stops there and the rest of the fill stands.
- A list box a script sets is drawn as MuPDF draws it, without its chosen rows marked (ADR 0051).
- A form whose totals were wrong when it was saved shows them so until a field is filled.
