package net.exyz.app

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import coil.ImageLoader
import net.exyz.app.data.DownloadWorker
import net.exyz.app.ui.account.BackupRestoreSession
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.fetch.Fetcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val EXYZ_USER_AGENT = "Exyz/${BuildConfig.VERSION_NAME} (native Android client)"

internal class ExyzWorkerFactory(
    private val appContainer: AppContainer,
) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? = when (workerClassName) {
        DownloadWorker::class.java.name -> DownloadWorker(appContext, workerParameters, appContainer)
        else -> null
    }
}

class ExyzApp : Application(), ImageLoaderFactory, Configuration.Provider {
    internal val appContainer: AppContainer by lazy { DefaultAppContainer(this) }
    internal val backupRestoreSession by lazy { BackupRestoreSession() }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(ExyzWorkerFactory(appContainer))
            .build()

    override fun newImageLoader(): ImageLoader {
        val gifFactory = ResumableGifFetcherFactory(appContainer.imageHttpClient)
        return ImageLoader.Builder(this)
            .okHttpClient(appContainer.imageHttpClient)
            .components {
                add(RetryingImageFetcher.Factory)
                add(gifFactory)
                add(Fetcher.Factory<Uri> { data, options, imageLoader ->
                    if (data.encodedPath?.endsWith(".gif", ignoreCase = true) == true) {
                        data.toString().toHttpUrlOrNull()?.let { gifFactory.create(it, options, imageLoader) }
                    } else {
                        null
                    }
                })
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
                else add(GifDecoder.Factory())
            }
            .build()
    }
}
