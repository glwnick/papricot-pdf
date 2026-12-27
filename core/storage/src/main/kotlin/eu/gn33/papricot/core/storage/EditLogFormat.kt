// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32

/**
 * How a log of unsaved edits is written (docs/adr/0037-unsaved-edits.md): records, each its payload's length, a CRC-32
 * of the payload, then the payload. The first record is the [Header]; each later one is an [EditStep]. A record cut
 * short or damaged ends the log there, as only the last one can be, by a crash while it was written.
 */
object EditLogFormat {
    /** The log of [uri], made to the file whose content had [fingerprint], by the app at [appVersion]. */
    data class Header(val uri: String, val fingerprint: FileFingerprint, val appVersion: Long)

    /** A log as read: its [header], and its [steps] up to the first that is not whole. */
    class Log(val header: Header, val steps: List<EditStep>)

    /** "PEDL", which every log starts with. */
    private const val MAGIC = 0x5045444C

    /**
     * Raised whenever the format changes; a log of another version is not read. 2: the outlines of ink (2026-12-14).
     * 3: line endings and cloudy borders (2026-12-15). 4: text boxes' font size and callout (2026-12-16). 5: notes' icon
     * and status (2026-12-16). 6: deleting several, moving, restyling and erasing (2026-12-17). 7: flattening, outline
     * entries and stamps (2026-12-17). 8: answers to forms' scripts (2026-12-23).
     * 9: resetting and flattening the form (2026-12-24). 10: signatures drawn, typed or from a picture (2026-12-24).
     * 11: moving, turning, deleting, copying and inserting pages (2026-12-26). 12: inserting pages of another file (2026-12-26).
     * 13: text added to pages (2026-12-27). 14: applying redactions (2026-12-27).
     * 15: marking many areas for redaction (2026-12-27).
     */
    private const val VERSION = 15

    /** Far beyond the largest step ([AnnotationContent.MAX_TEXT] characters and [AnnotationContent.MAX_POINTS] points). */
    internal const val MAX_RECORD_BYTES = 8 * 1024 * 1024

    private const val STEP_EDIT = 1
    private const val STEP_UNDO = 2
    private const val STEP_REDO = 3
    private const val STEP_SAVED_ASIDE = 4

    fun header(header: Header): ByteArray = record {
        writeInt(MAGIC)
        writeInt(VERSION)
        writeLong(header.appVersion)
        text(header.uri)
        writeLong(header.fingerprint.size)
        nullableLong(header.fingerprint.lastModified)
        text(header.fingerprint.edges)
    }

    /** [step] as written; [hold] keeps a file whose pages it puts in, and returns the name to find it by. */
    fun step(step: EditStep, hold: (DocumentSource) -> String): ByteArray = record(hold) {
        when (step) {
            is EditStep.Edit -> {
                writeByte(STEP_EDIT)
                edit(step.edit)
                writeInt(step.added?.value ?: 0)
                list(step.answers) { text(it.name) }
                list(step.copied) { writeInt(it) }
            }
            EditStep.Undo -> writeByte(STEP_UNDO)
            EditStep.Redo -> writeByte(STEP_REDO)
            EditStep.SavedAside -> writeByte(STEP_SAVED_ASIDE)
        }
    }

    /**
     * Reads a log from [input], with the files its steps put in from [held], by name; null if its header is not whole, or of
     * another version of the format.
     */
    fun read(input: InputStream, held: (name: String) -> DocumentSource): Log? {
        val records = DataInputStream(input.buffered())
        val header = records.nextRecord()?.let { payload -> parse(payload, held) { readHeader() } } ?: return null
        val steps = ArrayList<EditStep>()
        while (true) {
            steps += records.nextRecord()?.let { payload -> parse(payload, held) { readStep() } } ?: break
        }
        return Log(header, steps)
    }

    private fun record(hold: (DocumentSource) -> String = { "" }, write: EditWriter.() -> Unit): ByteArray {
        val payload = ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use { EditWriter(it, hold).write() } }.toByteArray()
        val crc = CRC32().apply { update(payload) }.value
        return ByteArrayOutputStream(payload.size + Int.SIZE_BYTES * 2).also { bytes ->
            DataOutputStream(bytes).use {
                it.writeInt(payload.size)
                it.writeInt(crc.toInt())
                it.write(payload)
            }
        }.toByteArray()
    }

    /** The next record's payload, or null at the end or where a record is not whole. */
    private fun DataInputStream.nextRecord(): ByteArray? = try {
        val length = readInt()
        val crc = readInt()
        if (length !in 0..MAX_RECORD_BYTES) {
            null
        } else {
            val payload = ByteArray(length).also(::readFully)
            payload.takeIf { CRC32().apply { update(it) }.value.toInt() == crc }
        }
    } catch (expected: EOFException) {
        null
    }

    /** [read] applied to [payload], or null if it does not hold what it should. */
    private fun <T : Any> parse(payload: ByteArray, held: (String) -> DocumentSource, read: EditReader.() -> T?): T? = try {
        DataInputStream(ByteArrayInputStream(payload)).use { EditReader(it, held).read() }
    } catch (expected: IOException) {
        null
    } catch (expected: IllegalArgumentException) {
        null
    }

    private fun EditReader.readHeader(): Header? {
        if (readInt() != MAGIC || readInt() != VERSION) return null
        val appVersion = readLong()
        val uri = text()
        val fingerprint = FileFingerprint(size = readLong(), lastModified = nullableLong(), edges = text())
        return Header(uri, fingerprint, appVersion)
    }

    private fun EditReader.readStep(): EditStep = when (val kind = readByte().toInt()) {
        STEP_EDIT -> EditStep.Edit(
            edit = edit(),
            added = readInt().takeIf { it != 0 }?.let(::AnnotationId),
            answers = list { ScriptButton.valueOf(text()) },
            copied = list { readInt() },
        )
        STEP_UNDO -> EditStep.Undo
        STEP_REDO -> EditStep.Redo
        STEP_SAVED_ASIDE -> EditStep.SavedAside
        else -> throw IOException("Unknown step $kind")
    }
}
