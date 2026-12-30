package net.exyz.app.ui.downloads

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.SiteSessionContainer
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.passesContentFilter
import net.exyz.app.data.toLocalPost
import net.exyz.app.state.DownloadFilter
import net.exyz.app.state.LibraryViewModel
import net.exyz.app.ui.ReaderPreferenceGate
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.PostDetailSource
import net.exyz.app.ui.rememberPoolPolicy
import net.exyz.app.ui.search.DownloadSearch

@Composable
internal fun DownloadsRoute(
    session: SiteSessionContainer,
    settingsStore: SettingsRepository,
    downloads: DownloadCoordinator,
    libraryVm: LibraryViewModel,
    navigator: AppNavigator,
    pageSnacks: SnackbarHostState,
    downloadFilter: DownloadFilter,
    onFilter: (DownloadFilter) -> Unit,
) {
    val site = session.site
    val siteSession = session.session
    val prefState by siteSession.preferences.state.collectAsStateWithLifecycle()
    val waiting = !prefState.filterReady
    val progressItems by libraryVm.readingProgress.collectAsStateWithLifecycle(libraryVm.readingProgress.replayCache.lastOrNull())
    if (!waiting && progressItems == null) {
        LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (!waiting) DownloadSearch(downloadFilter, onFilter)
    val readingProgress = remember(progressItems) { progressItems.orEmpty().associateBy { it.poolId } }
    val appSettings by settingsStore.settings.collectAsStateWithLifecycle()
    val epoch = siteSession.sessionEpoch.collectAsStateWithLifecycle().value
    val policy = siteSession.rememberPoolPolicy().copy(offlineOnly = true)

    fun openDownloadDetails(record: DownloadRecord) {
        if (record.site != site.id || waiting || record.postId in policy.revokedIds || record.postId in policy.deniedIds ||
            !record.passesContentFilter(policy.safe, policy.rules, policy.blockAuthors)
        ) {
            return
        }
        if (siteSession.postCache.get(record.postId) == null) {
            siteSession.postCache.put(record.toLocalPost())
        }
        navigator.openPost(record.postId, PostDetailSource.DOWNLOADS)
    }

    DownloadsScreen(
        site = site,
        downloadCoordinator = downloads,
        filter = downloadFilter,
        policy = policy,
        accessCurrent = { siteSession.isPolicyCurrent(epoch, policy) },
        snackbar = pageSnacks,
        preferenceStatus = {
            ReaderPreferenceGate(prefState, siteSession.preferences::refresh, login = navigator::openLogin) {}
        },
        onOpenDetails = ::openDownloadDetails,
        onOpenPool = { poolId, postId -> navigator.openPoolReader(poolId, postId, offlineOnly = true) },
        readingProgress = readingProgress,
        noteActions = DownloadNoteActions(
            refreshPost = { record -> downloads.refreshOfflineNotesSingle(site, record.postId) },
            refreshPool = { key -> downloads.refreshOfflineNotesPool(site, key.poolId) },
            loadOfflineNotes = { postId -> session.offlineNotesRepository.load(postId)?.notes },
            showNotes = appSettings.showNotes,
            onToggleShowNotes = settingsStore::setShowNotes,
        ),
    )
}
