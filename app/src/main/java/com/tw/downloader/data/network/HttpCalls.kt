package com.tw.downloader.data.network

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Response

/** Call on Dispatchers.IO. Cancellation closes the socket even during a blocking body read. */
internal suspend fun <T> Call.readResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        continuation.resumeWith(runCatching { execute().use(read) })
    }
