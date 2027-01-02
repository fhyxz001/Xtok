package com.tw.downloader.data.network

import com.tw.downloader.data.model.secureMediaUrl
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response

/** Likes and history of older versions can hold http links to sites that are only contacted over TLS now. */
internal val upgradeToTls = Interceptor { chain ->
    val request = chain.request()
    val address = request.url.toString()
    val secure = secureMediaUrl(address)
    chain.proceed(if (secure == address) request else request.newBuilder().url(secure).build())
}

/** Call on Dispatchers.IO. Cancellation closes the socket even during a blocking body read. */
internal suspend fun <T> Call.readResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        continuation.resumeWith(runCatching { execute().use(read) })
    }
