// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** The app's side of a signing (docs/adr/0059-digital-signing.md): it holds the key, which the engine never sees. */
interface IDocumentSigner {
    /** The signature over the content with this SHA-256 digest; null if the app could not sign, and knows why. */
    @nullable byte[] sign(in byte[] digest);
}
