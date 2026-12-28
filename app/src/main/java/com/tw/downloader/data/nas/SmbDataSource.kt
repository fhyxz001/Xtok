package com.tw.downloader.data.nas

import android.media.MediaDataSource
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import java.io.IOException

/**
 * Media3 DataSource backed by random-access SMB2/3 reads via smbj.
 * Supports arbitrary seek positions without reading from the start of the file.
 */
@UnstableApi
class SmbDataSource(private val conn: NasConnection) : BaseDataSource(false) {

    private var smbFile: com.hierynomus.smbj.share.File? = null
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false
    private val readBuffer = ByteArray(1024 * 1024)
    private var bufferPos = 0
    private var bufferLen = 0

    override fun open(dataSpec: DataSpec): Long {
        close()
        transferInitializing(dataSpec)
        val relPath = dataSpec.uri.path?.removePrefix("/")?.trimStart('/').orEmpty()
        if (relPath.isEmpty()) throw IOException("SMB 路径无效")
        uri = dataSpec.uri
        position = dataSpec.position
        bufferPos = 0
        bufferLen = 0

        val file = try {
            NasSmbPool.get(conn).openFile(relPath)
        } catch (first: Exception) {
            NasSmbPool.close(conn.id)
            try {
                NasSmbPool.get(conn).openFile(relPath)
            } catch (second: Exception) {
                throw IOException("SMB 打开文件失败：${second.message}", second)
            }
        }
        smbFile = file

        var endOfFile = -1L
        runCatching {
            endOfFile = file.getFileInformation(FileStandardInformation::class.java).endOfFile
        }
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            endOfFile >= 0 -> (endOfFile - position).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }

        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val file = smbFile ?: return C.RESULT_END_OF_INPUT
        val remainingBytes = remaining
        val toRead = if (remainingBytes == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), remainingBytes).toInt()
        }
        if (toRead <= 0) return C.RESULT_END_OF_INPUT

        // Refill a large read chunk so ExoPlayer's small read() calls don't cause a round trip each.
        if (bufferPos >= bufferLen) {
            val fetchSize = if (remainingBytes == C.LENGTH_UNSET.toLong()) {
                readBuffer.size
            } else {
                minOf(readBuffer.size.toLong(), remainingBytes).toInt()
            }
            if (fetchSize <= 0) return C.RESULT_END_OF_INPUT
            val fetched = try {
                file.read(readBuffer, position, 0, fetchSize)
            } catch (e: Exception) {
                throw IOException("SMB 读取失败：${e.message}", e)
            }
            if (fetched <= 0) return C.RESULT_END_OF_INPUT
            bufferPos = 0
            bufferLen = fetched
        }

        val n = minOf(toRead, bufferLen - bufferPos)
        System.arraycopy(readBuffer, bufferPos, buffer, offset, n)
        bufferPos += n
        position += n
        if (remainingBytes != C.LENGTH_UNSET.toLong()) remaining = remainingBytes - n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closeQuietly()
        if (opened) {
            opened = false
            transferEnded()
        }
        uri = null
    }

    private fun closeQuietly() {
        val file = smbFile
        smbFile = null
        if (file != null) runCatching { file.close() }
        bufferPos = 0
        bufferLen = 0
    }
}

@UnstableApi
class SmbDataSourceFactory(private val conn: NasConnection) : DataSource.Factory {
    override fun createDataSource(): DataSource = SmbDataSource(conn)
}

/**
 * MediaDataSource adapter so MediaMetadataRetriever can decode a poster frame
 * and duration from an SMB file with random access.
 */
class SmbMediaDataSource(conn: NasConnection, relPath: String) : MediaDataSource() {

    private val file: com.hierynomus.smbj.share.File
    private val fileSize: Long

    init {
        val holder = NasSmbPool.get(conn)
        file = holder.openFile(relPath)
        fileSize = try {
            file.getFileInformation(FileStandardInformation::class.java).endOfFile
        } catch (failure: Exception) {
            runCatching { file.close() }
            throw failure
        }
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, readSize: Int): Int {
        if (position >= fileSize || readSize <= 0) return -1
        val toRead = minOf(readSize.toLong(), fileSize - position).toInt()
        if (toRead <= 0) return -1
        val n = file.read(buffer, position, offset, toRead)
        return if (n <= 0) -1 else n
    }

    override fun getSize(): Long = fileSize

    override fun close() {
        runCatching { file.close() }
    }
}
