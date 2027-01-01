package net.exyz.app

import android.app.Application
import android.os.storage.StorageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.exyz.app.data.AndroidUpdateInstaller
import net.exyz.app.data.ApkInspector
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.AppUpdateDownloader
import net.exyz.app.data.BackupRestoreCoordinator
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.Credentials
import net.exyz.app.data.CredentialStore
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.LiveBackupStore
import net.exyz.app.data.NotesCache
import net.exyz.app.data.AndroidNetworkRecoveryMonitor
import net.exyz.app.data.NetworkRecoveryMonitor
import net.exyz.app.data.NoOpNetworkRecoveryMonitor
import net.exyz.app.data.OfflineNotesRepository
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.ReleaseGateway
import net.exyz.app.data.RestoredBackupSite
import net.exyz.app.data.accountScope
import net.exyz.app.data.RoomOfflineNotesStore
import net.exyz.app.data.SessionPoolCache
import net.exyz.app.data.SessionPostCache
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.SiteLibraryRepositories
import net.exyz.app.data.UpdateInstaller
import net.exyz.app.model.Site
import net.exyz.app.state.GalleryAccountSession
import net.exyz.app.state.SiteSession
import okhttp3.OkHttpClient

/** Process-lifetime dependency graph owned by [ExyzApp]. */
internal interface AppContainer {
    val applicationScope: CoroutineScope
    val httpClient: OkHttpClient
    val imageHttpClient: OkHttpClient
    val nativeClient: NativeClient
    val settingsRepository: SettingsRepository
    val database: AppDatabase
    val downloadCoordinator: DownloadCoordinator
    val backupCoordinator: BackupRestoreCoordinator
    val releaseGateway: ReleaseGateway
    val apkInspector: ApkInspector
    val appUpdateDownloader: AppUpdateDownloader
    val updateInstaller: UpdateInstaller

    fun siteLibraries(site: Site): SiteLibraryRepositories
    val networkRecoveryMonitor: NetworkRecoveryMonitor
    fun createSiteSession(site: Site): SiteSessionContainer
}

internal class DefaultAppContainer(
    private val application: Application,
    nativeBridgeTransport: NativeBridgeTransport? = null,
) : AppContainer {
    override val applicationScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request().newBuilder()
                .header("User-Agent", EXYZ_USER_AGENT)
                .build()
            chain.proceed(request)
        }.build()
    }

    override val imageHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .retryOnConnectionFailure(false)
            .addInterceptor(imageFetchCancellationInterceptor)
            .build()
    }

    override val nativeClient: NativeClient by lazy {
        if (nativeBridgeTransport != null) NativeClient(transport = nativeBridgeTransport)
        else NativeClient()
    }

    override val settingsRepository: SettingsRepository by lazy {
        SettingsRepository.create(application, applicationScope)
    }

    override val database: AppDatabase by lazy {
        AppDatabase.create(application)
    }

    private val libraryCache = mutableMapOf<Site, SiteLibraryRepositories>()

    override fun siteLibraries(site: Site): SiteLibraryRepositories = synchronized(libraryCache) {
        libraryCache.getOrPut(site) { SiteLibraryRepositories(application, database, site) }
    }

    override val downloadCoordinator: DownloadCoordinator by lazy {
        DownloadCoordinator(
            app = application,
            database = database,
            settingsRepository = settingsRepository,
            httpClient = httpClient,
            nativeClient = nativeClient,
            applicationScope = applicationScope,
        )
    }

    override val backupCoordinator: BackupRestoreCoordinator by lazy {
        BackupRestoreCoordinator(
            LiveBackupStore(
                context = application,
                settingsRepository = settingsRepository,
                siteLibraries = ::siteLibraries,
                downloadCoordinator = downloadCoordinator,
            )
        )
    }

    override val releaseGateway: ReleaseGateway by lazy {
        ReleaseGateway(httpClient)
    }

    override val apkInspector: ApkInspector by lazy {
        ApkInspector(application.packageManager)
    }

    override val appUpdateDownloader: AppUpdateDownloader by lazy {
        AppUpdateDownloader(
            httpClient = httpClient,
            cacheDir = application.cacheDir,
            inspector = apkInspector,
            dispatchStateDir = application.filesDir,
            storageManager = application.getSystemService(StorageManager::class.java),
        )
    }

    override val updateInstaller: UpdateInstaller by lazy {
        AndroidUpdateInstaller(application)
    }

    override val networkRecoveryMonitor: NetworkRecoveryMonitor by lazy {
        AndroidNetworkRecoveryMonitor(application)
    }

    override fun createSiteSession(site: Site): SiteSessionContainer {
        val libraries = siteLibraries(site)
        val credentialStore = CredentialStore(application, site)
        val container = SiteSessionContainer(
            site = site,
            credentialStore = credentialStore,
            libraries = libraries,
            galleryGateway = GalleryGateway(site, nativeClient),
            commentGateway = CommentGateway(site, nativeClient),
            preferencesGateway = PreferencesGateway(site, settingsRepository, nativeClient),
            offlineNotesRepository = OfflineNotesRepository(
                RoomOfflineNotesStore(database.offlineNoteDao()),
                site,
            ),
            notesCache = NotesCache(),
            accountSession = GalleryAccountSession(),
            initialSafeOnly = settingsRepository.settings.value.contentFor(site).safeOnly,
        )
        bootstrapSiteSession(
            site = site,
            session = container.session,
            scope = container.scope,
            settingsRepository = settingsRepository,
            loadCredentials = credentialStore::loadForBackup,
        )
        return container
    }
}

internal fun bootstrapSiteSession(
    site: Site,
    session: SiteSession,
    scope: CoroutineScope,
    settingsRepository: SettingsRepository,
    loadCredentials: () -> Credentials?,
) {
    session.safeOnly.value = settingsRepository.settings.value.contentFor(site).safeOnly
    scope.launch {
        settingsRepository.settings
            .map { it.contentFor(site).safeOnly }
            .distinctUntilChanged()
            .collect { session.safeOnly.value = it }
    }
    val account = try {
        loadCredentials()
    } catch (_: Exception) {
        session.blockUnverifiedStorage(settingsRepository, loadCredentials)
        return
    }
    session.switchAccount(account ?: Credentials.ANONYMOUS)
}

internal fun SiteSession.blockUnverifiedStorage(settings: SettingsRepository, loadCredentials: () -> Credentials?) {
    blockStorage { site ->
        withContext(Dispatchers.IO) {
            val account = try {
                loadCredentials()
            } catch (_: Exception) {
                return@withContext RestoredBackupSite(null, null, null, credentialsReadable = false)
            }
            val safeOnly = try {
                settings.readSafeOnly(site)
            } catch (_: Exception) {
                null
            }
            val searches = try {
                settings.savedSearches(site, account?.accountScope())
            } catch (_: Exception) {
                null
            }
            RestoredBackupSite(searches, account, safeOnly)
        }
    }
}

/** Collaborators scoped to a single active [Site] session. */
internal class SiteSessionContainer(
    val site: Site,
    val credentialStore: CredentialStore,
    val libraries: SiteLibraryRepositories,
    val galleryGateway: GalleryGateway,
    val commentGateway: CommentGateway,
    val preferencesGateway: PreferencesGateway,
    val offlineNotesRepository: OfflineNotesRepository,
    val notesCache: NotesCache,
    val postCache: SessionPostCache = SessionPostCache(),
    val poolCache: SessionPoolCache = SessionPoolCache(),
    val accountSession: GalleryAccountSession,
    initialSafeOnly: Boolean = false,
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    val session: SiteSession = SiteSession(
        site = site,
        scope = scope,
        galleryGateway = galleryGateway,
        preferencesGateway = preferencesGateway,
        accountSession = accountSession,
        postCache = postCache,
        poolCache = poolCache,
        notesCache = notesCache,
        initialSafeOnly = initialSafeOnly,
    ),
) {
    fun release() {
        session.release()
        scope.cancel()
    }
}

/** Retains a single active [Site] session container and per-[Site] [ViewModelStoreOwner]. */
internal class SiteSessionHost<S>(
    private val createSession: (Site) -> S,
    private val releaseSession: (S) -> Unit,
    networkRecoveryMonitor: NetworkRecoveryMonitor = NoOpNetworkRecoveryMonitor,
    private val onNetworkRecovered: (S) -> Unit = {},
) : ViewModel() {
    private var activeSite: Site? = null
    private var activeSession: S? = null
    private var activeOwner: SiteViewModelStoreOwner? = null
    private val stopMonitoring: () -> Unit = networkRecoveryMonitor.start {
        val current = synchronized(this) { activeSession }
        if (current != null) onNetworkRecovered(current)
    }

    fun currentSite(): Site? = synchronized(this) { activeSite }

    fun sessionFor(site: Site): S {
        synchronized(this) {
            val current = activeSession
            if (activeSite == site && current != null) return current
        }
        clear()
        val created = createSession(site)
        val owner = SiteViewModelStoreOwner()
        synchronized(this) {
            activeSite = site
            activeSession = created
            activeOwner = owner
        }
        return created
    }

    fun viewModelStoreOwnerFor(site: Site): ViewModelStoreOwner {
        sessionFor(site)
        return synchronized(this) { checkNotNull(activeOwner) }
    }

    fun clear() {
        val ownerToClear: SiteViewModelStoreOwner?
        val sessionToRelease: S?
        synchronized(this) {
            ownerToClear = activeOwner
            sessionToRelease = activeSession
            activeOwner = null
            activeSession = null
            activeSite = null
        }
        ownerToClear?.clear()
        sessionToRelease?.let(releaseSession)
    }

    override fun onCleared() {
        stopMonitoring()
        clear()
    }
}

private class SiteViewModelStoreOwner : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()

    fun clear() {
        viewModelStore.clear()
    }
}
