package net.exyz.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.model.Site

internal enum class BackupImpactStatus {
    CHANGE,
    CLEAR,
    UNCHANGED,
    OMITTED,
    NOT_SELECTED,
    UNKNOWN,
}

internal data class BackupCategoryImpact(
    val status: BackupImpactStatus,
    val localCount: Int? = null,
    val incomingCount: Int? = null,
    val desiredCount: Int? = null,
) {
    val hasUnknownImpact: Boolean get() = status == BackupImpactStatus.UNKNOWN
    val hasChange: Boolean get() = status == BackupImpactStatus.CHANGE || status == BackupImpactStatus.CLEAR
}

/** Captured in-memory local state used to detect intervening edits before commit. */
internal data class BackupSiteRestoreBasis(
    val site: Site,
    val libraryReadable: Boolean,
    val library: BackupSiteSnapshot?,
    val desiredLibrary: BackupSiteSnapshot?,
    val credentialsReadable: Boolean,
    val localAccount: BackupAccount?,
    val localScope: String?,
    val targetAccount: BackupAccount?,
    val targetScope: String?,
    val localSavedSearchesReadable: Boolean,
    val localSavedSearches: List<String>?,
    val targetSavedSearchesReadable: Boolean,
    val targetSavedSearches: List<String>?,
    val desiredSavedSearches: List<String>?,
) {
    override fun toString(): String =
        "BackupSiteRestoreBasis(site=$site, libraryReadable=$libraryReadable, credentialsReadable=$credentialsReadable, " +
            "localSavedSearchesReadable=$localSavedSearchesReadable, targetSavedSearchesReadable=$targetSavedSearchesReadable)"
}

internal data class BackupRestoreBasis(
    val mode: RestoreMode,
    val sites: Map<Site, BackupSiteRestoreBasis>,
    val settingsReadable: Boolean,
    val settings: BackupSettings?,
) {
    override fun toString(): String =
        "BackupRestoreBasis(sites=${sites.keys}, settingsReadable=$settingsReadable)"
}

internal data class BackupSiteRestorePlan(
    val site: Site,
    val postBookmarks: BackupCategoryImpact,
    val bookmarkFolders: BackupCategoryImpact,
    val poolBookmarks: BackupCategoryImpact,
    val readingProgress: BackupCategoryImpact,
    val artistSubscriptions: BackupCategoryImpact,
    val browsingHistory: BackupCategoryImpact,
    val savedSearches: BackupCategoryImpact,
    val account: BackupCategoryImpact,
    val preservesLocalAccount: Boolean = false,
    val accountScopeChanges: Boolean = false,
    val guestPreferencesImpact: BackupImpactStatus = BackupImpactStatus.NOT_SELECTED,
    val siteContentImpact: BackupImpactStatus = BackupImpactStatus.NOT_SELECTED,
) {
    val hasUnknownImpact: Boolean
        get() = listOf(
            postBookmarks,
            bookmarkFolders,
            poolBookmarks,
            readingProgress,
            artistSubscriptions,
            browsingHistory,
            savedSearches,
            account,
        ).any { it.hasUnknownImpact } ||
            guestPreferencesImpact == BackupImpactStatus.UNKNOWN ||
            siteContentImpact == BackupImpactStatus.UNKNOWN

    val hasChanges: Boolean
        get() = listOf(
            postBookmarks,
            bookmarkFolders,
            poolBookmarks,
            readingProgress,
            artistSubscriptions,
            browsingHistory,
            savedSearches,
            account,
        ).any { it.hasChange } ||
            guestPreferencesImpact == BackupImpactStatus.CHANGE ||
            guestPreferencesImpact == BackupImpactStatus.CLEAR ||
            siteContentImpact == BackupImpactStatus.CHANGE
}

internal data class BackupSettingsRestorePlan(
    val overall: BackupImpactStatus,
    val downloadSettings: BackupImpactStatus,
    val activeSiteChanges: Boolean = false,
)

internal data class BackupRestorePlan(
    val backup: PreparedBackup,
    val options: RestoreOptions,
    val sites: Map<Site, BackupSiteRestorePlan>,
    val settings: BackupSettingsRestorePlan,
    val omittedSites: Set<Site>,
    val skippedSiteIds: Set<String>,
    val basis: BackupRestoreBasis,
) {
    val hasUnknownImpact: Boolean
        get() = sites.values.any { it.hasUnknownImpact } ||
            settings.overall == BackupImpactStatus.UNKNOWN ||
            settings.downloadSettings == BackupImpactStatus.UNKNOWN

    val hasChanges: Boolean
        get() = sites.values.any { it.hasChanges } ||
            settings.overall == BackupImpactStatus.CHANGE ||
            settings.overall == BackupImpactStatus.CLEAR ||
            settings.downloadSettings == BackupImpactStatus.CHANGE

    /** Completed categories are historical results. They no longer authorize any writes. */
    fun differsFrom(approved: BackupRestorePlan, attempt: RestoreAttempt = RestoreAttempt(backup.payload.snapshot, options)): Boolean {
        if (backup !== approved.backup || options != approved.options) return true
        val replace = options.mode == RestoreMode.REPLACE
        val applySettings = attempt.pending(RestoreCategory.SETTINGS)
        if (applySettings && settings != approved.settings) return true
        if (applySettings && replace && basis.settings != approved.basis.settings) {
            val incoming = checkNotNull(backup.payload.snapshot.settings)
            if (!incoming.sameBasis(basis.settings, approved.basis.settings, sites.keys)) return true
        }
        for ((site, next) in sites) {
            val prior = approved.sites.getValue(site)
            val current = basis.sites.getValue(site)
            val old = approved.basis.sites.getValue(site)
            if (applySettings && (next.guestPreferencesImpact != prior.guestPreferencesImpact ||
                    next.siteContentImpact != prior.siteContentImpact)) return true
            for (category in libraryCategories) {
                if (!attempt.pending(category, site)) continue
                if (next.impact(category) != prior.impact(category)) return true
                if (category == RestoreCategory.POST_BOOKMARKS && next.bookmarkFolders != prior.bookmarkFolders) return true
                if (replace && current.library != null && old.library != null && !current.library.matches(category, old.library)) return true
            }
            if (attempt.pending(RestoreCategory.ACCOUNT, site)) {
                if (next.account != prior.account || next.preservesLocalAccount != prior.preservesLocalAccount ||
                    next.accountScopeChanges != prior.accountScopeChanges || replace && current.localAccount != old.localAccount) return true
            }
            if (attempt.pending(RestoreCategory.SAVED_SEARCHES, site)) {
                if (next.savedSearches != prior.savedSearches || current.targetScope != old.targetScope ||
                    current.credentialsReadable != old.credentialsReadable) return true
                if (replace && (current.targetAccount != old.targetAccount || current.targetSavedSearches != old.targetSavedSearches)) return true
            }
        }
        return false
    }
}

private fun BackupSiteRestorePlan.impact(category: RestoreCategory) = when (category) {
    RestoreCategory.POST_BOOKMARKS -> postBookmarks
    RestoreCategory.POOL_BOOKMARKS -> poolBookmarks
    RestoreCategory.READING_PROGRESS -> readingProgress
    RestoreCategory.ARTIST_SUBSCRIPTIONS -> artistSubscriptions
    RestoreCategory.BROWSING_HISTORY -> browsingHistory
    else -> error("Expected library category")
}

/** Compare only keys which this Backup can overwrite. */
internal fun BackupSettings.sameBasis(first: BackupSettings?, second: BackupSettings?, includedSites: Set<Site>): Boolean {
    if (first == null || second == null) return first == second
    return first.copy(
        activeSite = if (activeSite == null) second.activeSite else first.activeSite,
        siteContent = second.siteContent.filterKeys { it !in includedSites || it !in siteContent } +
            first.siteContent.filterKeys { it in includedSites && it in siteContent },
        guestPreferences = second.guestPreferences.filterKeys { it !in includedSites } +
            first.guestPreferences.filterKeys { it in includedSites },
    ) == second
}

/** Computes actual local-vs-desired restore impact without writing any data. */
internal suspend fun BackupRestoreCoordinator.plan(
    backup: PreparedBackup,
    options: RestoreOptions = RestoreOptions(),
    attempt: RestoreAttempt = RestoreAttempt(backup.payload.snapshot, options),
    approved: BackupRestorePlan? = null,
): BackupRestorePlan = withContext(Dispatchers.IO) {
    val payload = backup.payload
    val includedSites = payload.snapshot.sites.keys
    val replace = options.mode == RestoreMode.REPLACE
    val incomingSettings = payload.snapshot.settings

    val (settingsReadable, localSettings) = if (incomingSettings != null && options.applySettings) {
        readOptional { store.readSettings() }
    } else {
        false to null
    }

    val desiredSettings = if (incomingSettings != null && options.applySettings && settingsReadable && localSettings != null) {
        desiredBackupSettings(localSettings, incomingSettings, includedSites)
    } else null

    val settingsPlan = when {
        incomingSettings == null -> BackupSettingsRestorePlan(BackupImpactStatus.OMITTED, BackupImpactStatus.OMITTED)
        !options.applySettings -> BackupSettingsRestorePlan(BackupImpactStatus.NOT_SELECTED, BackupImpactStatus.NOT_SELECTED)
        !settingsReadable || localSettings == null || desiredSettings == null ->
            BackupSettingsRestorePlan(BackupImpactStatus.UNKNOWN, BackupImpactStatus.UNKNOWN)
        else -> {
            val current = localSettings.normalized()
            val downloadChanged = current.download != desiredSettings.download
            val anyGuestCleared = includedSites.any { site ->
                current.guestPreferences[site] != null && desiredSettings.guestPreferences[site] == null
            }
            val otherChanged = !sameNonDownloadSettings(current, desiredSettings)
            val overall = when {
                anyGuestCleared -> BackupImpactStatus.CLEAR
                otherChanged || downloadChanged -> BackupImpactStatus.CHANGE
                else -> BackupImpactStatus.UNCHANGED
            }
            val download = if (downloadChanged) BackupImpactStatus.CHANGE else BackupImpactStatus.UNCHANGED
            BackupSettingsRestorePlan(
                overall = overall,
                downloadSettings = download,
                activeSiteChanges = current.activeSite != desiredSettings.activeSite,
            )
        }
    }

    val sitePlans = linkedMapOf<Site, BackupSiteRestorePlan>()
    val siteBases = linkedMapOf<Site, BackupSiteRestoreBasis>()

    for ((site, incomingSite) in payload.snapshot.sites) {
        val includesHistory = incomingSite.browsingHistory != null
        val (libraryReadable, localLibrary) = readOptional { store.readLibrary(site, includesHistory) }
        val (credentialsReadable, rawCredentials) = readOptional { store.readCredentials(site) }
        val localAccount = rawCredentials?.takeIf { it.isSignedIn }?.let { BackupAccount.fromCredentials(site, it) }
        val currentScope = localAccount?.toCredentials()?.accountScope()
        val incomingAccount = payload.snapshot.accounts?.get(site)?.takeIf { attempt.pending(RestoreCategory.ACCOUNT, site) }
        // Merge can sign a guest in before the atomic searches edit. Keep reading that guest source on resume.
        val prior = approved?.basis?.sites?.get(site)
        val localScope = if (!replace && prior != null && prior.targetScope == currentScope && prior.localScope == null) null else currentScope

        val targetAccountKnown = credentialsReadable || (replace && incomingAccount != null)
        val targetAccount = when {
            !targetAccountKnown -> null
            incomingAccount == null -> localAccount
            replace || localAccount == null -> incomingAccount
            else -> localAccount
        }
        val targetScope = if (targetAccountKnown) targetAccount?.toCredentials()?.accountScope() else null

        val (localSearchesReadable, localSearches) = if (credentialsReadable) {
            readOptional { store.readSavedSearches(site, localScope) }
        } else {
            false to null
        }

        val (targetSearchesReadable, targetSearches) = when {
            !targetAccountKnown -> false to null
            credentialsReadable && targetScope == localScope -> localSearchesReadable to localSearches
            else -> readOptional { store.readSavedSearches(site, targetScope) }
        }

        val desiredSite = localLibrary?.let { reconcileSite(it, incomingSite, replace) }

        val postBookmarks = if (libraryReadable && localLibrary != null && desiredSite != null) {
            compareListImpact(localLibrary.bookmarks.bookmarks, incomingSite.bookmarks.bookmarks, desiredSite.bookmarks.bookmarks, replace)
        } else unknownImpact(incomingSite.bookmarks.bookmarks.size)

        val bookmarkFolders = if (libraryReadable && localLibrary != null && desiredSite != null) {
            compareListImpact(localLibrary.bookmarks.folders, incomingSite.bookmarks.folders, desiredSite.bookmarks.folders, replace)
        } else unknownImpact(incomingSite.bookmarks.folders.size)

        val poolBookmarks = if (libraryReadable && localLibrary != null && desiredSite != null) {
            compareListImpact(localLibrary.poolBookmarks, incomingSite.poolBookmarks, desiredSite.poolBookmarks, replace)
        } else unknownImpact(incomingSite.poolBookmarks.size)

        val readingProgress = if (libraryReadable && localLibrary != null && desiredSite != null) {
            compareListImpact(localLibrary.readingProgress, incomingSite.readingProgress, desiredSite.readingProgress, replace)
        } else unknownImpact(incomingSite.readingProgress.size)

        val artistSubscriptions = if (libraryReadable && localLibrary != null && desiredSite != null) {
            compareListImpact(localLibrary.artistSubscriptions, incomingSite.artistSubscriptions, desiredSite.artistSubscriptions, replace)
        } else unknownImpact(incomingSite.artistSubscriptions.size)

        val browsingHistory = when {
            incomingSite.browsingHistory == null -> BackupCategoryImpact(BackupImpactStatus.OMITTED)
            libraryReadable && localLibrary != null && desiredSite != null -> compareListImpact(
                local = localLibrary.browsingHistory.orEmpty(),
                incoming = incomingSite.browsingHistory,
                desired = desiredSite.browsingHistory.orEmpty(),
                replace = replace,
            )
            else -> unknownImpact(incomingSite.browsingHistory.size)
        }

        val desiredQueries = when {
            !targetAccountKnown || targetSearches == null -> null
            replace -> incomingSite.savedSearches
            localSearches == null -> null
            localScope == targetScope -> (targetSearches + incomingSite.savedSearches).distinct()
            else -> (localSearches + targetSearches + incomingSite.savedSearches).distinct()
        }
        val savedSearches = if (targetSearches == null || desiredQueries == null) {
            unknownImpact(incomingSite.savedSearches.size)
        } else compareListImpact(targetSearches, incomingSite.savedSearches, desiredQueries, replace)

        val preservesLocalAccount = credentialsReadable && incomingAccount != null && !replace && localAccount != null && localAccount != incomingAccount
        val accountScopeChanges = credentialsReadable && currentScope != targetScope
        val accountImpact = when {
            incomingAccount == null -> {
                val localCount = if (credentialsReadable) (if (localAccount != null) 1 else 0) else null
                BackupCategoryImpact(
                    status = BackupImpactStatus.OMITTED,
                    localCount = localCount,
                    incomingCount = null,
                    desiredCount = localCount,
                )
            }
            !credentialsReadable -> unknownImpact(1)
            else -> BackupCategoryImpact(
                status = if (localAccount == targetAccount) BackupImpactStatus.UNCHANGED else BackupImpactStatus.CHANGE,
                localCount = if (localAccount != null) 1 else 0,
                incomingCount = 1,
                desiredCount = 1,
            )
        }

        val siteContentImpact = when {
            incomingSettings == null -> BackupImpactStatus.OMITTED
            !options.applySettings -> BackupImpactStatus.NOT_SELECTED
            !settingsReadable || localSettings == null || desiredSettings == null -> BackupImpactStatus.UNKNOWN
            site !in incomingSettings.siteContent -> BackupImpactStatus.OMITTED
            localSettings.siteContent[site] != desiredSettings.siteContent[site] -> BackupImpactStatus.CHANGE
            else -> BackupImpactStatus.UNCHANGED
        }

        val guestPreferencesImpact = when {
            incomingSettings == null -> BackupImpactStatus.OMITTED
            !options.applySettings -> BackupImpactStatus.NOT_SELECTED
            !settingsReadable || localSettings == null || desiredSettings == null -> BackupImpactStatus.UNKNOWN
            else -> {
                val localGuest = localSettings.guestPreferences[site]
                val desiredGuest = desiredSettings.guestPreferences[site]
                when {
                    localGuest == desiredGuest -> BackupImpactStatus.UNCHANGED
                    desiredGuest == null && localGuest != null -> BackupImpactStatus.CLEAR
                    else -> BackupImpactStatus.CHANGE
                }
            }
        }

        sitePlans[site] = BackupSiteRestorePlan(
            site = site,
            postBookmarks = postBookmarks,
            bookmarkFolders = bookmarkFolders,
            poolBookmarks = poolBookmarks,
            readingProgress = readingProgress,
            artistSubscriptions = artistSubscriptions,
            browsingHistory = browsingHistory,
            savedSearches = savedSearches,
            account = accountImpact,
            preservesLocalAccount = preservesLocalAccount,
            accountScopeChanges = accountScopeChanges,
            guestPreferencesImpact = guestPreferencesImpact,
            siteContentImpact = siteContentImpact,
        )

        siteBases[site] = BackupSiteRestoreBasis(
            site = site,
            libraryReadable = libraryReadable,
            library = localLibrary,
            desiredLibrary = desiredSite,
            credentialsReadable = credentialsReadable,
            localAccount = localAccount,
            localScope = localScope,
            targetAccount = targetAccount,
            targetScope = targetScope,
            localSavedSearchesReadable = localSearchesReadable,
            localSavedSearches = localSearches,
            targetSavedSearchesReadable = targetSearchesReadable,
            targetSavedSearches = targetSearches,
            desiredSavedSearches = desiredQueries,
        )
    }

    BackupRestorePlan(
        backup = backup,
        options = options,
        sites = sitePlans,
        settings = settingsPlan,
        omittedSites = Site.entries.toSet() - includedSites,
        skippedSiteIds = payload.skippedSiteIds,
        basis = BackupRestoreBasis(
            mode = options.mode,
            sites = siteBases,
            settingsReadable = settingsReadable,
            settings = localSettings?.normalized(),
        ),
    )
}

private suspend fun <T> readOptional(read: suspend () -> T): Pair<Boolean, T?> = try {
    true to read()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false to null
}

private fun unknownImpact(incomingCount: Int?): BackupCategoryImpact =
    BackupCategoryImpact(
        status = BackupImpactStatus.UNKNOWN,
        localCount = null,
        incomingCount = incomingCount,
        desiredCount = null,
    )

private fun <T> compareListImpact(
    local: List<T>,
    incoming: List<T>,
    desired: List<T>,
    replace: Boolean,
): BackupCategoryImpact {
    val status = when {
        local == desired -> BackupImpactStatus.UNCHANGED
        replace && incoming.isEmpty() && local.isNotEmpty() -> BackupImpactStatus.CLEAR
        else -> BackupImpactStatus.CHANGE
    }
    return BackupCategoryImpact(
        status = status,
        localCount = local.size,
        incomingCount = incoming.size,
        desiredCount = desired.size,
    )
}

private fun desiredBackupSettings(
    local: BackupSettings,
    incoming: BackupSettings,
    includedSites: Set<Site>,
): BackupSettings {
    val current = local.normalized()
    val candidate = incoming.normalized()
    return candidate.copy(
        activeSite = candidate.activeSite ?: current.activeSite,
        siteContent = current.siteContent + candidate.siteContent.filterKeys { it in includedSites },
        guestPreferences = current.guestPreferences.filterKeys { it !in includedSites } +
            candidate.guestPreferences.filterKeys { it in includedSites },
    )
}

private fun sameNonDownloadSettings(local: BackupSettings, desired: BackupSettings): Boolean =
    local.activeSite == desired.activeSite &&
        local.themeMode == desired.themeMode &&
        local.demoTheme == desired.demoTheme &&
        local.cornerRadiusScale == desired.cornerRadiusScale &&
        local.bottomBarBlur == desired.bottomBarBlur &&
        local.bottomBarShowLabels == desired.bottomBarShowLabels &&
        local.showBottomBar == desired.showBottomBar &&
        local.showNotes == desired.showNotes &&
        local.recordBrowsingHistory == desired.recordBrowsingHistory &&
        local.checkUpdatesOnStartup == desired.checkUpdatesOnStartup &&
        local.galleryDisplays == desired.galleryDisplays &&
        local.media == desired.media &&
        local.playbackLoop == desired.playbackLoop &&
        local.playbackVolume == desired.playbackVolume &&
        local.playbackLastVolume == desired.playbackLastVolume &&
        local.siteContent == desired.siteContent &&
        local.guestPreferences == desired.guestPreferences
