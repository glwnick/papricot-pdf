// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import android.util.Log
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.model.FontDetails
import java.io.IOException

/** Both ends of reading a font in the isolated engine (docs/adr/0078-fonts-for-added-text.md). */
internal object FontCalls {
    private const val TAG = "PapricotEngine"

    /** Longer names are cut: they are shown in a list. */
    private const val MAX_NAME = 100

    /** The engine's end: has [reader] read what the app sent. */
    fun answer(reader: FontReader, file: ParcelFileDescriptor?, memory: SharedMemory?, target: ParcelFileDescriptor): FontReply {
        val reply = FontReply()
        val source = when {
            file != null -> FileDescriptorSource("font", file.fileDescriptor, file)
            memory != null -> SharedMemorySource(memory)
            else -> throw IllegalArgumentException("No font")
        }
        source.use {
            FileDescriptorFile("font", target.fileDescriptor, target).use { written ->
                reply.error = EngineCalls().run { reply.take(reader.readFont(source, written)) }
            }
        }
        return reply
    }

    private fun FontReply.take(result: FontReading) {
        reading = when (result) {
            is FontReading.Usable -> EngineProtocol.FONT_USABLE
            FontReading.NoFont -> EngineProtocol.FONT_NONE
            FontReading.NotAllowed -> EngineProtocol.FONT_NOT_ALLOWED
            FontReading.ReadError -> EngineProtocol.FONT_READ_ERROR
        }
        (result as? FontReading.Usable)?.details?.let {
            family = it.family
            style = it.style
            bold = it.bold
            italic = it.italic
        }
    }

    /** The app's end: has [service] read [source] into [target]. */
    fun ask(service: IEngineService, source: DocumentSource, target: FileDescriptorFile): FontReading = try {
        val reply = ParcelFileDescriptor.dup(target.fileDescriptor).use { written ->
            SourceTransfer.send(
                source,
                service.asBinder(),
                file = { service.readFont(it, null, written) },
                memory = { service.readFont(null, it, written) },
            )
        }
        // Null for an empty file, which is not sent at all.
        if (reply?.error == EngineProtocol.ERROR_NOT_WRITTEN) throw FontNotWrittenException()
        reply?.let(::readingOf) ?: FontReading.NoFont
    } catch (e: FontNotWrittenException) {
        throw e
    } catch (expected: IOException) {
        FontReading.ReadError
    } catch (e: RemoteException) {
        throw EngineDiedException(e)
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        Log.w(TAG, "The engine failed to read the font", e)
        FontReading.NoFont
    }

    private class FontNotWrittenException : IOException("The font cannot be written")

    /** From the engine's process, so checked: what is not known is no font. */
    private fun readingOf(reply: FontReply): FontReading = when {
        reply.error != EngineProtocol.OK -> FontReading.NoFont
        reply.reading == EngineProtocol.FONT_USABLE ->
            FontReading.Usable(FontDetails(shown(reply.family), shown(reply.style), reply.bold, reply.italic))
        reply.reading == EngineProtocol.FONT_NOT_ALLOWED -> FontReading.NotAllowed
        reply.reading == EngineProtocol.FONT_READ_ERROR -> FontReading.ReadError
        else -> FontReading.NoFont
    }

    private fun shown(name: String?): String = name.orEmpty().filterNot { it.isISOControl() }.trim().take(MAX_NAME)
}
