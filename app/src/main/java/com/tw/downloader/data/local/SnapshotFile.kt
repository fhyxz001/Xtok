package com.tw.downloader.data.local

import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException

/** Callers serialize read/modify/write operations. A malformed file is never treated as empty. */
internal class SnapshotFile<T>(path: File, private val serializer: KSerializer<T>) {
    private val file = AtomicFile(path)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun read(): T? = withContext(Dispatchers.IO) {
        try {
            json.decodeFromString(serializer, file.readFully().decodeToString())
        } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            null
        }
    }

    suspend fun write(value: T) = withContext(Dispatchers.IO) {
        val bytes = json.encodeToString(serializer, value).encodeToByteArray()
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}
