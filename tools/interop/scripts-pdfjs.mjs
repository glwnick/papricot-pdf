// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Fills in a PDF form in pdf.js, as Firefox does with the form's scripts running, and prints what its fields hold then,
// for tools/interop/check-scripts.py.
//
// Usage: node scripts-pdfjs.mjs PDFJS_DIR PDF STEPS
// PDFJS_DIR is the Node project tools/interop/fetch.py installed pdf.js into; STEPS a JSON file with the list "steps" of
// {name, value} to fill in, in order. Writes a JSON object of the full name and value of each field a script or a step
// set to standard output.

import { readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const [pdfjsDir, path, stepsPath] = process.argv.slice(2);
const dist = join(pdfjsDir, "node_modules", "pdfjs-dist");
const pdfjs = await import(pathToFileURL(join(dist, "legacy", "build", "pdf.mjs")).href);
const loading = pdfjs.getDocument({ data: new Uint8Array(readFileSync(path)), isEvalSupported: false, verbosity: 0 });
const document = await loading.promise;
const objects = await document.getFieldObjects();
const calculationOrder = await document.getCalculationOrderIds();

// The interpreter's module is read from disk: nothing here goes to a network.
globalThis.fetch = async (url) =>
  new Response(readFileSync(fileURLToPath(url)), { headers: { "Content-Type": "application/wasm" } });

// What the sandbox takes from a browser's window: only what it calls, so nothing it runs reaches further.
const values = {};
const nameOf = {};
for (const [name, fields] of objects) for (const field of fields) nameOf[field.id] = name;
globalThis.window = {
  setTimeout: () => 0,
  clearTimeout: () => {},
  setInterval: () => 0,
  clearInterval: () => {},
  alert: () => {},
  confirm: () => false,
  prompt: () => null,
  URL,
  console,
  CustomEvent: class { constructor(type, init) { this.detail = init.detail; } },
  dispatchEvent({ detail }) {
    if (detail.id in nameOf && "value" in detail) values[nameOf[detail.id]] = detail.value;
  },
};
const { QuickJSSandbox } = await import(pathToFileURL(join(dist, "legacy", "build", "pdf.sandbox.mjs")).href);
const sandbox = await QuickJSSandbox(pathToFileURL(join(dist, "wasm")).href + "/");
sandbox.create({
  objects,
  calculationOrder,
  appInfo: { platform: "linux", language: "en-US" },
  docInfo: { filename: "form.pdf", filesize: 0, numPages: document.numPages, URL: "", baseURL: "", authors: [], actions: {} },
});
sandbox.dispatchEvent({ id: "doc", name: "Open" });
for (const { name, value } of JSON.parse(readFileSync(stepsPath, "utf-8")).steps) {
  const field = objects.get(name).find((one) => one.type !== "") ?? objects.get(name)[0];
  sandbox.dispatchEvent({ id: field.id, name: "Keystroke", value, willCommit: true, commitKey: 1, selStart: 0, selEnd: value.length });
}
process.stdout.write(JSON.stringify(values));
sandbox.nukeSandbox();
await loading.destroy();
process.exit(0);
