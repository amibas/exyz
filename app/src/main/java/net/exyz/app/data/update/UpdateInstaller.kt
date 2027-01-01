package net.exyz.app.data

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File

internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"

internal sealed interface UpdateLaunchResult {
    data object Launched : UpdateLaunchResult
    data object Unavailable : UpdateLaunchResult
}

internal interface UpdateInstaller {
    fun canRequestPackageInstalls(): Boolean
    fun openUnknownAppSourcesSettings(activity: Activity): UpdateLaunchResult
    fun launchInstaller(activity: Activity, apkFile: File): UpdateLaunchResult
}

internal class AndroidUpdateInstaller(
    context: Context,
) : UpdateInstaller {
    private val app = context.applicationContext
    private val authority = "${app.packageName}.updates"

    override fun canRequestPackageInstalls(): Boolean =
        app.packageManager.canRequestPackageInstalls()

    override fun openUnknownAppSourcesSettings(activity: Activity): UpdateLaunchResult {
        if (activity.isFinishing || activity.isDestroyed) return UpdateLaunchResult.Unavailable
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            "package:${app.packageName}".toUri(),
        )
        return startSafely(activity, intent)
    }

    override fun launchInstaller(activity: Activity, apkFile: File): UpdateLaunchResult {
        if (activity.isFinishing || activity.isDestroyed) return UpdateLaunchResult.Unavailable
        val uri = try {
            FileProvider.getUriForFile(app, authority, apkFile)
        } catch (_: IllegalArgumentException) {
            return UpdateLaunchResult.Unavailable
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return startSafely(activity, intent)
    }

    private fun startSafely(activity: Activity, intent: Intent): UpdateLaunchResult = try {
        activity.startActivity(intent)
        UpdateLaunchResult.Launched
    } catch (_: ActivityNotFoundException) {
        UpdateLaunchResult.Unavailable
    } catch (_: SecurityException) {
        UpdateLaunchResult.Unavailable
    }
}
