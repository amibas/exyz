package net.exyz.app.ui.downloads

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import net.exyz.app.R
import net.exyz.app.model.DownloadLocation

@Composable
internal fun downloadLocationLabel(location: DownloadLocation): String = stringResource(when (location) {
    DownloadLocation.DOWNLOADS -> R.string.download_location_downloads
    DownloadLocation.PICTURES -> R.string.download_location_pictures
    DownloadLocation.MOVIES -> R.string.download_location_movies
})
