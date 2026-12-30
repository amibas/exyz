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
import androidx.work.await
import androidx.work.workDataOf
import net.exyz.app.AppContainer
import net.exyz.app.R
import java.util.concurrent.TimeUnit

internal sealed interface DrainWorkerOutcome {
    data object Success : DrainWorkerOutcome
    data class Retry(val backoffMs: Long, val wifiOnly: Boolean) : DrainWorkerOutcome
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
    private val reschedule: suspend (wifiOnly: Boolean) -> Unit,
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
        val outcome = try {
            val result = drain { snapshot ->
                val now = clock()
                if (now - lastNotifyAt >= notifyThrottleMs || snapshot.progressPercent == 100) {
                    lastNotifyAt = now
                    updateNotification(snapshot)
                }
            }
            when (result) {
                DownloadDrainResult.Completed -> DrainWorkerOutcome.Success
                is DownloadDrainResult.Retry -> DrainWorkerOutcome.Retry(result.backoffMs, result.wifiOnly)
                is DownloadDrainResult.Paused -> DrainWorkerOutcome.Reschedule(result.wifiOnly)
            }
        } finally {
            releaseForeground()
        }
        if (outcome is DrainWorkerOutcome.Reschedule) {
            reschedule(outcome.wifiOnly)
        }
        return outcome
    }
}

internal class WorkManagerDownloadScheduler(
    private val enqueueUnique: suspend (
        uniqueWorkName: String,
        policy: ExistingWorkPolicy,
        request: OneTimeWorkRequest,
    ) -> Unit,
) : DownloadScheduler {
    constructor(context: Context) : this(enqueueFor(context.applicationContext))

    override suspend fun schedule(wifiOnly: Boolean) {
        enqueue(wifiOnly, ExistingWorkPolicy.KEEP, initialDelayMs = 0L, retryAttempt = 0)
    }

    override suspend fun reschedule(wifiOnly: Boolean) {
        enqueue(wifiOnly, ExistingWorkPolicy.REPLACE, initialDelayMs = 0L, retryAttempt = 0)
    }

    suspend fun scheduleAfterFinish(
        wifiOnly: Boolean,
        initialDelayMs: Long = 0L,
        retryAttempt: Int = 0,
    ) {
        enqueue(wifiOnly, ExistingWorkPolicy.APPEND_OR_REPLACE, initialDelayMs, retryAttempt)
    }

    private suspend fun enqueue(
        wifiOnly: Boolean,
        policy: ExistingWorkPolicy,
        initialDelayMs: Long,
        retryAttempt: Int,
    ) {
        val request = buildDownloadWorkRequest(
            wifiOnly = wifiOnly,
            initialDelayMs = initialDelayMs,
            retryAttempt = retryAttempt,
        )
        enqueueUnique(DownloadWorker.UNIQUE_WORK_NAME, policy, request)
    }

    private companion object {
        fun enqueueFor(app: Context): suspend (String, ExistingWorkPolicy, OneTimeWorkRequest) -> Unit =
            { name, policy, request ->
                WorkManager.getInstance(app)
                    .enqueueUniqueWork(name, policy, request)
                    .await()
            }
    }
}

internal fun buildDownloadWorkRequest(
    wifiOnly: Boolean,
    initialDelayMs: Long = 0L,
    retryAttempt: Int = 0,
): OneTimeWorkRequest {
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
        .setInputData(workDataOf(DownloadWorker.KEY_RETRY_ATTEMPT to retryAttempt))
        .apply {
            if (initialDelayMs > 0L) {
                setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            }
        }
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
        val retryAttempt = inputData.getInt(KEY_RETRY_ATTEMPT, 0)
        val scheduler = WorkManagerDownloadScheduler(applicationContext)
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
                scheduler.scheduleAfterFinish(wifiOnly = wifiOnly)
            },
        )
        return when (val outcome = runner.run()) {
            DrainWorkerOutcome.Success -> Result.success()
            is DrainWorkerOutcome.Retry -> {
                if (retryAttempt < MAX_WORKER_RETRIES) {
                    scheduler.scheduleAfterFinish(
                        wifiOnly = outcome.wifiOnly,
                        initialDelayMs = outcome.backoffMs.coerceAtLeast(0L),
                        retryAttempt = retryAttempt + 1,
                    )
                    Result.success()
                } else {
                    Result.failure()
                }
            }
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
        const val KEY_RETRY_ATTEMPT = "retry_attempt"
        const val MAX_WORKER_RETRIES = 5
    }
}
