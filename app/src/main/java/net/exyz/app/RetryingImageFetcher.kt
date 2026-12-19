package net.exyz.app

import android.net.Uri
import coil.ImageLoader
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.network.HttpException
import coil.request.Options
import coil.request.Tags
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Interceptor
import okio.FileSystem
import okio.Path.Companion.toOkioPath

internal object ImageRetryPolicy {
    const val MAX_RETRIES = 2
    private const val INITIAL_BACKOFF_MS = 250L

    fun isTransientStatus(code: Int): Boolean = code in 500..599

    fun backoffMillis(attempt: Int): Long = INITIAL_BACKOFF_MS shl attempt
}

internal class RetryingImageFetcher(
    private val delegate: Fetcher,
    private val cacheDirectory: () -> File,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                val result = delegate.fetch()
                return if (result is SourceResult) materialize(result) else result
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (retries == ImageRetryPolicy.MAX_RETRIES) throw error
            } catch (error: HttpException) {
                currentCoroutineContext().ensureActive()
                if (!ImageRetryPolicy.isTransientStatus(error.response.code) ||
                    retries == ImageRetryPolicy.MAX_RETRIES
                ) throw error
            }
            pause(ImageRetryPolicy.backoffMillis(retries++))
        }
    }

    private suspend fun materialize(result: SourceResult): SourceResult {
        val context = currentCoroutineContext()
        val source = result.source
        if (source.fileOrNull() != null) {
            if (!context.job.isActive) {
                source.close()
                context.ensureActive()
            }
            return result
        }
        // Coil normally writes the complete response into its disk cache. When that is
        // unavailable (e.g. a no-store response), finish reading into a disposable file.
        var temporary: File? = null
        try {
            return source.use {
                val file = File.createTempFile("image-", ".tmp", cacheDirectory()).also { temporary = it }
                val path = file.toOkioPath()
                val body = source.source()
                FileSystem.SYSTEM.write(path) {
                    while (true) {
                        context.ensureActive()
                        if (body.read(buffer, 8192L) == -1L) break
                        emitCompleteSegments()
                    }
                }
                context.ensureActive()
                result.copy(source = ImageSource(path, closeable = Closeable { file.delete() }))
            }
        } catch (error: Throwable) {
            temporary?.delete()
            throw error
        }
    }

    object Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (!handles(data.scheme, data.encodedPath) || !options.networkCachePolicy.readEnabled) return null
            val components = imageLoader.components
            val index = components.fetcherFactories.indexOfFirst { (factory) -> factory === this }
            if (index == -1) return null
            val call = ImageFetchCall()
            val tags = Tags.from(options.tags.asMap() + (ImageFetchCall::class.java to call))
            val delegate = components.newFetcher(data, options.copy(tags = tags), imageLoader, index + 1)?.first
                ?: return null
            val fetcher = RetryingImageFetcher(delegate, { options.context.cacheDir })
            return Fetcher { call.cancelWithRequest(fetcher) }
        }

        fun handles(scheme: String?, path: String?): Boolean =
            (scheme == "http" || scheme == "https") && path?.endsWith(".gif", ignoreCase = true) != true
    }
}

/** Cancels OkHttp during body reads as well as while Coil waits for the headers. */
private class ImageFetchCall {
    private var call: Call? = null
    private var cancelled = false

    @Synchronized
    fun attach(call: Call) {
        if (cancelled) call.cancel() else this.call = call
    }

    @Synchronized
    private fun cancel() {
        cancelled = true
        call?.cancel()
        call = null
    }

    suspend fun cancelWithRequest(fetcher: Fetcher): FetchResult? {
        var result: FetchResult? = null
        try {
            return coroutineScope {
                val requestJob = coroutineContext.job
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (requestJob.isCancelled) cancel()
                    }
                }
                try {
                    fetcher.fetch().also { result = it }
                } finally {
                    watcher.cancel()
                }
            }
        } catch (cancelled: CancellationException) {
            (result as? SourceResult)?.source?.close()
            throw cancelled
        }
    }
}

internal val imageFetchCancellationInterceptor = Interceptor { chain ->
    val request = chain.request()
    request.tag(ImageFetchCall::class.java)?.attach(chain.call())
    chain.proceed(request)
}
