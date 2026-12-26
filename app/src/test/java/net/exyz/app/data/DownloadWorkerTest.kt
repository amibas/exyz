package net.exyz.app.data

import androidx.work.NetworkType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadWorkerTest {
    @Test
    fun networkTypeMapsWifiOnlyPreference() {
        assertEquals(NetworkType.UNMETERED, networkTypeFor(wifiOnly = true))
        assertEquals(NetworkType.CONNECTED, networkTypeFor(wifiOnly = false))
    }

    @Test
    fun buildDownloadWorkRequestSetsConstraintsAndUniqueTag() {
        val wifiRequest = buildDownloadWorkRequest(wifiOnly = true)
        assertEquals(NetworkType.UNMETERED, wifiRequest.workSpec.constraints.requiredNetworkType)
        assertTrue(DownloadWorker.UNIQUE_WORK_NAME in wifiRequest.tags)

        val anyRequest = buildDownloadWorkRequest(wifiOnly = false)
        assertEquals(NetworkType.CONNECTED, anyRequest.workSpec.constraints.requiredNetworkType)
        assertTrue(DownloadWorker.UNIQUE_WORK_NAME in anyRequest.tags)
        assertEquals(0L, anyRequest.workSpec.initialDelay)
        assertEquals(0, anyRequest.workSpec.input.getInt(DownloadWorker.KEY_RETRY_ATTEMPT, -1))

        val delayedRequest = buildDownloadWorkRequest(
            wifiOnly = true,
            initialDelayMs = 15_000L,
            retryAttempt = 2,
        )
        assertEquals(15_000L, delayedRequest.workSpec.initialDelay)
        assertEquals(2, delayedRequest.workSpec.input.getInt(DownloadWorker.KEY_RETRY_ATTEMPT, -1))
    }

    @Test
    fun drainRunnerSkipsForegroundWhenQueueIsEmpty() = runBlocking {
        var attached = false
        var drained = false
        var released = false
        val runner = DownloadDrainRunner(
            hasPendingWork = { false },
            drain = { drained = true; DownloadDrainResult.Completed },
            attachForeground = { attached = true },
            updateNotification = {},
            releaseForeground = { released = true },
            reschedule = {},
        )

        val outcome = runner.run()

        assertEquals(DrainWorkerOutcome.Success, outcome)
        assertFalse(attached)
        assertFalse(drained)
        assertFalse(released)
    }

    @Test
    fun drainRunnerAttachesForegroundThrottlesUpdatesAndReleasesOnCompletion() = runBlocking {
        val events = mutableListOf<String>()
        val notified = mutableListOf<Int?>()
        var now = 1_000L
        val runner = DownloadDrainRunner(
            hasPendingWork = { true },
            drain = { onProgress ->
                events += "drain"
                onProgress(DownloadDrainSnapshot(1, 2, 10, 10, 100))
                now += 200L
                onProgress(DownloadDrainSnapshot(1, 2, 30, 30, 100))
                now += 400L
                onProgress(DownloadDrainSnapshot(1, 1, 70, 70, 100))
                now += 50L
                onProgress(DownloadDrainSnapshot(1, 1, 100, 100, 100))
                DownloadDrainResult.Completed
            },
            attachForeground = { events += "attach" },
            updateNotification = { notified += it.progressPercent },
            releaseForeground = { events += "release" },
            reschedule = { error("must not reschedule") },
            clock = { now },
            notifyThrottleMs = 500L,
        )

        val outcome = runner.run()

        assertEquals(DrainWorkerOutcome.Success, outcome)
        assertEquals(listOf("attach", "drain", "release"), events)
        assertEquals(listOf(70, 100), notified)
    }

    @Test
    fun drainRunnerReleasesForegroundAndPropagatesRetryAndPauseReschedule() = runBlocking {
        var released = 0
        val retryRunner = DownloadDrainRunner(
            hasPendingWork = { true },
            drain = { DownloadDrainResult.Retry(backoffMs = 5_000L, wifiOnly = true) },
            attachForeground = {},
            updateNotification = {},
            releaseForeground = { released++ },
            reschedule = { error("must not reschedule") },
        )
        assertEquals(DrainWorkerOutcome.Retry(5_000L, wifiOnly = true), retryRunner.run())
        assertEquals(1, released)

        val pauseEvents = mutableListOf<String>()
        val pauseRunner = DownloadDrainRunner(
            hasPendingWork = { true },
            drain = { DownloadDrainResult.Paused(DownloadPauseReason.QUEUED_FOR_WIFI, wifiOnly = true) },
            attachForeground = {},
            updateNotification = {},
            releaseForeground = {
                released++
                pauseEvents += "release"
            },
            reschedule = { wifiOnly ->
                pauseEvents += "reschedule:$wifiOnly"
            },
        )
        assertEquals(DrainWorkerOutcome.Reschedule(wifiOnly = true), pauseRunner.run())
        assertEquals(listOf("release", "reschedule:true"), pauseEvents)
        assertEquals(2, released)
    }

    @Test
    fun drainRunnerReleasesForegroundEvenWhenDrainThrows() = runBlocking {
        var released = false
        val runner = DownloadDrainRunner(
            hasPendingWork = { true },
            drain = { throw IllegalStateException("boom") },
            attachForeground = {},
            updateNotification = {},
            releaseForeground = { released = true },
            reschedule = {},
        )

        val failure = runCatching { runner.run() }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(released)
    }
}
