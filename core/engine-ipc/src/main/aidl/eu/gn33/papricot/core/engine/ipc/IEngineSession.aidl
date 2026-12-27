// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import android.os.ParcelFileDescriptor;
import eu.gn33.papricot.core.engine.ipc.AnnotationParcel;
import eu.gn33.papricot.core.engine.ipc.AnnotationsEditParcel;
import eu.gn33.papricot.core.engine.ipc.CompressionReply;
import eu.gn33.papricot.core.engine.ipc.DocumentEditParcel;
import eu.gn33.papricot.core.engine.ipc.StampParcel;
import eu.gn33.papricot.core.engine.ipc.AnnotationsReply;
import eu.gn33.papricot.core.engine.ipc.EditReply;
import eu.gn33.papricot.core.engine.ipc.FormWidgetsReply;
import eu.gn33.papricot.core.engine.ipc.LinksReply;
import eu.gn33.papricot.core.engine.ipc.MetadataReply;
import eu.gn33.papricot.core.engine.ipc.OutlineReply;
import eu.gn33.papricot.core.engine.ipc.PageLabelsReply;
import eu.gn33.papricot.core.engine.ipc.SaveReply;
import eu.gn33.papricot.core.engine.ipc.PageSizeReply;
import eu.gn33.papricot.core.engine.ipc.PageSizesReply;
import eu.gn33.papricot.core.engine.ipc.SearchReply;
import eu.gn33.papricot.core.engine.ipc.IDocumentSigner;
import eu.gn33.papricot.core.engine.ipc.SignReply;
import eu.gn33.papricot.core.engine.ipc.SignatureParcel;
import eu.gn33.papricot.core.engine.ipc.BoxesReply;
import eu.gn33.papricot.core.engine.ipc.BytesReply;
import eu.gn33.papricot.core.engine.ipc.SignaturesReply;
import eu.gn33.papricot.core.engine.ipc.TextLayoutReply;
import eu.gn33.papricot.core.engine.ipc.TextReply;

/**
 * One open document in the engine process.
 * Invalid arguments throw IllegalArgumentException and calls after close throw IllegalStateException; both cross
 * binder unchanged. Engine failures are reported as an EngineProtocol error code, never as other exceptions.
 */
interface IEngineSession {
    /** What the document says of itself now. */
    MetadataReply metadata();

    /** Fills counts, one for each HiddenData, with how much there is of it; returns an error code. */
    int hiddenData(out int[] counts);

    /** Fills counts with the marks for redaction, the pages that have any, and, if asked, the titles that repeat a marked text; returns an error code. */
    int pendingRedactions(boolean withTitles, out int[] counts);

    PageSizeReply pageSize(int page);

    /** Sizes of count pages from first; cancel(requestId) aborts it. */
    PageSizesReply pageSizes(long requestId, int first, int count);

    /**
     * Renders into target as tightly packed RGBA_8888 premultiplied rows and returns an error code.
     * cancel(requestId) aborts it. Request ids are shared with pageSizes.
     */
    int render(long requestId, int page, float zoom, int left, int top, int width, int height, in SharedMemory target);

    oneway void cancel(long requestId);

    TextReply text(int page);

    /** The first areas of the page of a kind, by the ordinal of PageAreaKind, at most its max. */
    BoxesReply areas(int page, int kind);

    /** The page's text from the char with index first on, as much as fits a reply; cancel(requestId) aborts it. */
    TextLayoutReply textLayout(long requestId, int page, int first);

    /** The matches of the page from the one with index first on, as many as fit a reply; cancel(requestId) aborts it. */
    SearchReply search(long requestId, int page, String text, boolean matchCase, boolean wholeWords, int first);

    /** The first links of the page, as many as fit a reply; a real page has far fewer. */
    LinksReply links(int page);

    /** The outline's entries from first, as many as fit a reply; cancel(requestId) aborts it. */
    OutlineReply outline(long requestId, int first);

    /** cancel(requestId) aborts it. */
    PageLabelsReply pageLabels(long requestId);

    /** The page's annotations from the one with index first on, as many as fit a reply. */
    AnnotationsReply annotations(int page, int first);

    /** An edit of the page by EngineProtocol's EDIT_ action: content for adding and changing, id for changing and deleting. */
    EditReply edit(int page, int action, int id, in @nullable AnnotationParcel content);

    /** An edit of annotations already on the page: deleting, moving, restyling, erasing ink or flattening. */
    EditReply editAnnotations(int page, in AnnotationsEditParcel edit);

    /** A stamp added to the page: words, or the picture in picture (docs/adr/0046-outline-stamps-flattening.md). */
    EditReply addStamp(int page, in StampParcel stamp, in @nullable SharedMemory picture);

    /**
     * An edit of the whole document: flattening every annotation, adding outline entries, or changing what it says of itself, for
     * example.
     */
    EditReply editDocument(in DocumentEditParcel edit);

    /** The page's form widgets from the one with index first on, as many as fit a reply. */
    FormWidgetsReply formWidgets(int page, int first);

    /** How many fields the form requires that have no value, or one of EngineProtocol's ERROR_ codes, negated. */
    int countMissingFields();

    /**
     * A form field filled with value (EngineProtocol's EDIT_FILL), its values chosen (EDIT_CHOOSE) or toggled
     * (EDIT_TOGGLE, both null) through widget. The form's scripts run with answers to what they ask, as ordinals of
     * ScriptButton; null runs none (docs/adr/0053-form-scripts.md).
     */
    EditReply fillField(
        int page, int action, int widget, in @nullable String value, in @nullable String[] values, in @nullable int[] answers);

    /**
     * The count pages of the PDF in file, which needs no password, put before the page at before
     * (docs/adr/0067-copying-pages-between-documents.md): read from its descriptor, or from memory for one that is not a file.
     */
    EditReply insertPages(in @nullable ParcelFileDescriptor file, in @nullable SharedMemory memory, int count, int before);

    /** The font the reader added as id, for text on pages (docs/adr/0079-text-on-pages.md): read as insertPages reads a file. */
    int addFont(String id, in @nullable ParcelFileDescriptor file, in @nullable SharedMemory memory);

    EditReply undo();

    EditReply redo();

    EditReply editState();

    /**
     * Writes the document into target, an empty private file open for reading and writing, checks it, and reads the
     * document from it from then on (docs/adr/0036-saving.md).
     */
    SaveReply save(in ParcelFileDescriptor target);

    /**
     * Writes the document into target, as save does, but goes on reading it from where it did, protected with ownerPassword
     * and openPassword (null to open without one), denying the permissions with their ordinals in denied, or with no
     * protection if ownerPassword is null (docs/adr/0074-password-protection.md). currentOwner is the password that allows
     * it, if the document denies something. Returns an error code.
     */
    int protect(
        in @nullable String openPassword, in @nullable String ownerPassword, in int[] denied, in @nullable String currentOwner,
        in ParcelFileDescriptor target);

    /** Sets found[0] to whether anything but links lies over the pages; returns an error code. */
    int hasMoreThanPages(out boolean[] found);

    /**
     * Writes the document into target for a printer, with its annotations or without, by way of work, both empty private files
     * open for reading and writing (docs/adr/0028-print.md). Returns an error code.
     */
    int writeForPrint(in ParcelFileDescriptor work, in ParcelFileDescriptor target, boolean annotations);

    /**
     * Writes the document into work, an empty private file open for reading and writing, to make it smaller there while this
     * session goes on as before (docs/adr/0076-compressing.md).
     */
    CompressionReply startCompressing(in ParcelFileDescriptor work);

    /**
     * Writes these pages into target, an empty private file, as a PDF of their own, and returns an error code;
     * cancel(requestId) aborts it.
     */
    int extractPages(long requestId, in int[] pages, in ParcelFileDescriptor target);

    /**
     * Writes the document and a digital signature on the page, which signer makes, into target, as save does, but goes on
     * reading the document from where it did (docs/adr/0059-digital-signing.md).
     */
    SignReply sign(
        int page, in SignatureParcel signature, in @nullable SharedMemory picture, IDocumentSigner signer,
        in ParcelFileDescriptor target);

    /**
     * Draws how a signature showing picture and lines will look in a field width by height points large into target, as
     * render does; returns one of EngineProtocol's ERROR_ codes.
     */
    int previewSignature(
        in @nullable String[] lines, in @nullable SharedMemory picture, float width, float height, float zoom,
        in SharedMemory target);

    /**
     * The signatures of the document's file from the one with index first on, without their contents
     * (docs/adr/0062-signature-validation.md); cancel(requestId) aborts it.
     */
    SignaturesReply signatures(long requestId, int first);

    /** The contents from byte first on, as many as fit a reply, of a signature of those last read. */
    BytesReply signatureContents(int index, int first);

    /**
     * The digest, by the ordinal of DigestAlgorithm, of the document's file up to firstEnd and from secondStart to end;
     * cancel(requestId) aborts it.
     */
    BytesReply digestOf(long requestId, long firstEnd, long secondStart, long end, int algorithm);

    oneway void close();
}
