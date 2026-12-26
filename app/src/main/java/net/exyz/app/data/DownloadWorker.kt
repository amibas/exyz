package net.exyz.app.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import net.exyz.app.AppContainer
import net.exyz.app.R
import java.util.concurrent.TimeUnit

internal sealed interface DrainWorkerOutcome {
    data object Success : DrainWorkerOutcome
    data class Retry(val backoffMs: Long) : DrainWorkerOutcome
    data class Reschedule(val wifiOnly: Boolean) : DrainWorkerOutcome
}

internal fun networkTypeFor(wifiOnly: Boolean): NetworkType =
    if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

/** Pure-JVM coordinator for worker lifecycle and on-demand foreground attachment. */
internal class DownloadDrainRunner(
    private val hasPendingWork: suspend () -> Boolean,
    private val drain: suspend (onProgress: (DownloadDrainSnapshot) -> Unit) -> DownloadDrainResult,
    private val attachForeground: suspend (DownloadDrainSnapshot) -> Unit,
    private val updateNotification: (DownloadDrainSnapshot) -> Unit,
    private val releaseForeground: () -> Unit,
    private val reschedule: (wifiOnly: Boolean) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val notifyThrottleMs: Long = 500L,
) {
    suspend fun run(): DrainWorkerOutcome {
        if (!hasPendingWork()) return DrainWorkerOutcome.Success
        var lastNotifyAt = clock()
        attachForeground(
            DownloadDrainSnapshot(
                activeCount = 1,
                remainingCount = 1,
                progressPercent = null,
                bytesDownloaded = 0L,
                totalBytes = 0L,
            ),
        )
        return try {
            val result = drain { snapshot ->
                val now = clock()
                if (now - lastNotifyAt >= notifyThrottleMs || snapshot.progressPercent == 100) {
                    lastNotifyAt = now
                    updateNotification(snapshot)
                }
            }
            when (result) {
                DownloadDrainResult.Completed -> DrainWorkerOutcome.Success
                is DownloadDrainResult.Retry -> DrainWorkerOutcome.Retry(result.backoffMs)
                is DownloadDrainResult.Paused -> {
                    reschedule(result.wifiOnly)
                    DrainWorkerOutcome.Reschedule(result.wifiOnly)
                }
            }
        } finally {
            releaseForeground()
        }
    }
}

internal class WorkManagerDownloadScheduler(
    context: Context,
) : DownloadScheduler {
    private val app = context.applicationContext

    override fun schedule(wifiOnly: Boolean) {
        enqueue(wifiOnly, ExistingWorkPolicy.KEEP)
    }

    override fun reschedule(wifiOnly: Boolean) {
        enqueue(wifiOnly, ExistingWorkPolicy.REPLACE)
    }

    private fun enqueue(wifiOnly: Boolean, policy: ExistingWorkPolicy) {
        val request = buildDownloadWorkRequest(wifiOnly)
        try {
            WorkManager.getInstance(app).enqueueUniqueWork(
                DownloadWorker.UNIQUE_WORK_NAME,
                policy,
                request,
            )
        } catch (_: IllegalStateException) {
            // WorkManager may be uninitialized in isolated test hosts.
        }
    }
}

internal fun buildDownloadWorkRequest(wifiOnly: Boolean): OneTimeWorkRequest {
    val constraints = Constraints.Builder()
        .setRequiredNetworkType(networkTypeFor(wifiOnly))
        .build()
    return OneTimeWorkRequestBuilder<DownloadWorker>()
        .setConstraints(constraints)
        .setBackoffCriteria(
            BackoffPolicy.EXPONENTIAL,
            WorkRequest.MIN_BACKOFF_MILLIS,
            TimeUnit.MILLISECONDS,
        )
        .addTag(DownloadWorker.UNIQUE_WORK_NAME)
        .build()
}

internal class DownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val container: AppContainer,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val coordinator = container.downloadCoordinator
        coordinator.initialize()
        val runner = DownloadDrainRunner(
            hasPendingWork = { coordinator.hasPendingWork() },
            drain = { onProgress ->
                coordinator.drainQueue(onProgress = onProgress)
            },
            attachForeground = { snapshot ->
                ensureChannel()
                try {
                    setForeground(createForegroundInfo(snapshot))
                } catch (_: Exception) {
                    // Android 12+/14+ FGS launch restrictions or denied POST_NOTIFICATIONS must not block downloads.
                }
            },
            updateNotification = { snapshot ->
                postNotification(snapshot)
            },
            releaseForeground = {
                try {
                    NotificationManagerCompat.from(applicationContext).cancel(NOTIFICATION_ID)
                } catch (_: Exception) {
                    // Best-effort cleanup.
                }
            },
            reschedule = { wifiOnly ->
                WorkManagerDownloadScheduler(applicationContext).reschedule(wifiOnly)
            },
        )
        return when (runner.run()) {
            DrainWorkerOutcome.Success -> Result.success()
            is DrainWorkerOutcome.Retry -> Result.retry()
            is DrainWorkerOutcome.Reschedule -> Result.success()
        }
    }

    private fun ensureChannel() {
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            applicationContext.getString(R.string.download_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = applicationContext.getString(R.string.download_notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(snapshot: DownloadDrainSnapshot): Notification {
        val count = snapshot.remainingCount.coerceAtLeast(1)
        val title = applicationContext.resources.getQuantityString(
            R.plurals.download_notification_title,
            count,
            count,
        )
        val cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                applicationContext.getString(R.string.download_notification_cancel),
                cancelIntent,
            )
        val percent = snapshot.progressPercent
        if (percent != null) {
            builder.setProgress(100, percent, false)
            builder.setContentText(
                applicationContext.getString(R.string.download_notification_progress, percent, count),
            )
        } else {
            builder.setProgress(100, 0, true)
        }
        return builder.build()
    }

    private fun createForegroundInfo(snapshot: DownloadDrainSnapshot): ForegroundInfo {
        val notification = buildNotification(snapshot)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun postNotification(snapshot: DownloadDrainSnapshot) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, buildNotification(snapshot))
        } catch (_: SecurityException) {
            // Permission revoked mid-download.
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "exyz_download_drain"
        const val CHANNEL_ID = "exyz_downloads"
        const val NOTIFICATION_ID = 1001
    }
}
