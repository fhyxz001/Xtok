package com.tw.downloader.data.download

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLongArray

/** A sparse file's length is not a resume offset. Each range has its own contiguous prefix. */
internal class RangeCheckpoint(
    private val file: File,
    private val url: String,
    private val validator: String,
    private val total: Long,
    count: Int,
) {
    private val length = (total - 1) / count + 1
    private val offsets = AtomicLongArray(count)
    fun start(index: Int) = index * length
    fun end(index: Int) = minOf(total, start(index) + length) - 1
    fun next(index: Int) = start(index) + offsets.get(index)
    fun advance(index: Int, bytes: Int) { offsets.addAndGet(index, bytes.toLong()) }

    fun restore(fileSize: Long): Long? = runCatching {
        DataInputStream(file.inputStream().buffered()).use { input ->
            require(input.readUTF() == url && input.readUTF() == validator)
            require(input.readLong() == total && input.readInt() == offsets.length() && fileSize <= total)
            val saved = LongArray(offsets.length()) { i ->
                input.readLong().also {
                    require(it in 0..(end(i) - start(i) + 1) && (it == 0L || start(i) + it <= fileSize))
                }
            }
            saved.forEachIndexed(offsets::set)
            saved.sum()
        }
    }.getOrNull()

    @Synchronized fun flush(channel: FileChannel) {
        val snapshot = LongArray(offsets.length(), offsets::get)
        channel.force(false) // Never advertise bytes that haven't reached disk yet.
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeUTF(url)
            out.writeUTF(validator)
            out.writeLong(total)
            out.writeInt(snapshot.size)
            snapshot.forEach(out::writeLong)
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
