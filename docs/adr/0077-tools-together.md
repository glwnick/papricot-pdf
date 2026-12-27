# ADR 0077: Tools together

Status: accepted, 2026-12-27.

## Context

Each tool was built and tested on a document as it is found: opened, whole, saved.
People use one after the other, often without a save between, on documents that are signed, protected, damaged or lent, on phones that are full.
None of that may damage the reader's file, lose edits, or undo what a tool before did.

## Decision

### Two kinds of tools

- **Edits** (organizing, removing hidden data, details, flattening) change the open document, can be undone, and wait for a save.
- **Rewrites** (protecting, compressing) write a new file with the unsaved edits in it, and never touch the open document.
  The file is checked, then replaces the reader's, and the document is opened again from it (`DocumentRewrite`, `Reopening`).

A rewrite is therefore also a save: afterwards nothing is unsaved, and nothing can be undone.
Until the new file has replaced the old one, everything is as it was: the reader's file, the open document, its unsaved edits and what is kept of them.
So whatever stops a rewrite (the engine dies, the phone is full, the file takes no writes, the reader leaves) needs no repair, and the same dialog can try again.
A document that cannot be written offers only a copy.
A signed document asks before a tool that writes it anew even opens.

### Removing hidden data counts unsaved edits

A document with unsaved edits has one more earlier version than its file: the one before them.
A save that appends leaves it there, so a comment deleted a moment ago could still be read out of a file that "Remove hidden data" had called clean.
`HiddenData.EarlierVersions` counts it from the first edit on, and removing it makes the save write the file without it.

## How it is checked

- `ToolsTogetherTest` (`:core:engine-ipc`) runs an edit, a page move, the removal of hidden data, compressing and protecting through the isolated engine, on a document of each kind: in all 120 orders on the one that has most hidden, and on the others in 24, where each tool comes in every place, and before and after each other one.
  Texts, looks, the edit, what is hidden, the password and the original are checked after each.
- `ToolFaultsTest` (`:feature:viewer`) stops the engine and leaves the document in the middle of a rewrite, takes the room and the right to write away, and goes on with the same dialog; the file must be as it was, and no file of the app's own may be left.
- `ToolsTogetherEndToEndTest` (`:e2e`) does the three likeliest combinations as a reader does: a page turned, then compressed without a save; files merged, compressed and protected; hidden data removed, then protected without a save.

## Consequences

- A new tool is one of the two kinds, and gets a step in `ToolsTogetherTest`.
- With unsaved edits, "Remove hidden data" always finds something.
