package net.exyz.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import net.exyz.app.data.SettingsRepository
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import okhttp3.OkHttpClient

internal const val EXYZ_USER_AGENT = "Exyz/${BuildConfig.VERSION_NAME} (native Android client)"

internal val exyzHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request().newBuilder()
            .header("User-Agent", EXYZ_USER_AGENT)
            .build()
        chain.proceed(request)
    }.build()
}

internal val exyzImageHttpClient: OkHttpClient by lazy {
    exyzHttpClient.newBuilder()
        .retryOnConnectionFailure(false)
        .addInterceptor(imageFetchCancellationInterceptor)
        .build()
}

class ExyzApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(SettingsRepository.get(this).settings.value.themeMode)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(exyzImageHttpClient)
        .components {
            add(RetryingImageFetcher.Factory)
            if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
            else add(GifDecoder.Factory())
        }
        .build()
}
