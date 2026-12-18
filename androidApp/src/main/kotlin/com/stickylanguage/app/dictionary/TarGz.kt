package com.stickylanguage.app.dictionary

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** Just enough of the tar format to unpack the Kiwi model; Android has no built-in reader. */
internal object TarGz {
    private const val BLOCK = 512
    private const val NAME_LENGTH = 100
    private const val SIZE_OFFSET = 124
    private const val SIZE_LENGTH = 12
    private const val TYPE_OFFSET = 156

    /** Writes every regular file straight into [target], without the archive's folders. */
    fun extractFlat(archive: File, target: File) {
        check(target.mkdirs() || target.isDirectory) { "Couldn't create ${target.name}" }
        GZIPInputStream(archive.inputStream().buffered()).use { input ->
            val header = ByteArray(BLOCK)
            while (true) {
                input.readBlock(header, BLOCK)
                if (header.all { it == 0.toByte() }) return // End-of-archive marker.
                // Only the last part of the path is used, so an entry can't be written outside target.
                val name = header.string(0, NAME_LENGTH).substringAfterLast('/')
                val size = header.string(SIZE_OFFSET, SIZE_LENGTH).trim().toLong(radix = 8)
                val type = header[TYPE_OFFSET].toInt().toChar()
                val isFile = (type == '0' || type == '\u0000') && name.isNotEmpty() && name != "." && name != ".."
                if (isFile) {
                    File(target, name).outputStream().use { output -> input.forEachChunk(size) { b, n -> output.write(b, 0, n) } }
                } else {
                    input.forEachChunk(size) { _, _ -> }
                }
                val padding = (BLOCK - size % BLOCK) % BLOCK
                input.forEachChunk(padding) { _, _ -> }
            }
        }
    }

    private fun ByteArray.string(offset: Int, length: Int): String =
        String(this, offset, length, Charsets.UTF_8).substringBefore('\u0000')

    private fun InputStream.readBlock(buffer: ByteArray, length: Int) {
        var filled = 0
        while (filled < length) {
            val read = read(buffer, filled, length - filled)
            if (read < 0) throw EOFException("The archive is incomplete")
            filled += read
        }
    }

    private inline fun InputStream.forEachChunk(size: Long, action: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var remaining = size
        while (remaining > 0) {
            val read = read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (read < 0) throw EOFException("The archive is incomplete")
            action(buffer, read)
            remaining -= read
        }
    }
}
