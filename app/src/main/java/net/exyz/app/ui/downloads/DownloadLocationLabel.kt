package net.exyz.app.ui.downloads

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import net.exyz.app.R
import net.exyz.app.data.DownloadPauseReason
import net.exyz.app.model.DownloadLocation

@Composable
internal fun downloadLocationLabel(location: DownloadLocation): String = stringResource(when (location) {
    DownloadLocation.PRIVATE -> R.string.download_location_private
    DownloadLocation.DOWNLOADS -> R.string.download_location_downloads
    DownloadLocation.PICTURES -> R.string.download_location_pictures
    DownloadLocation.MOVIES -> R.string.download_location_movies
})

@StringRes
internal fun downloadPauseLabelRes(reason: DownloadPauseReason): Int = when (reason) {
    DownloadPauseReason.WAITING_TO_RETRY -> R.string.download_paused_retry
    DownloadPauseReason.WAITING_FOR_NETWORK -> R.string.download_paused_network
    DownloadPauseReason.QUEUED_FOR_WIFI -> R.string.download_paused_wifi
    DownloadPauseReason.PAUSED -> R.string.download_paused
}

@Composable
internal fun downloadPauseLabel(reason: DownloadPauseReason): String = stringResource(downloadPauseLabelRes(reason))
