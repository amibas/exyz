package net.exyz.app.data

import net.exyz.app.model.Site

internal enum class RestoreCategory {
    POST_BOOKMARKS, POOL_BOOKMARKS, READING_PROGRESS, ARTIST_SUBSCRIPTIONS, BROWSING_HISTORY,
    ACCOUNT, SAVED_SEARCHES, SETTINGS, DOWNLOAD_SETTINGS, SESSION,
}

internal enum class RestoreStatus { RESTORED, MATCHING, OMITTED, UNSELECTED, FAILED, NOT_ATTEMPTED, UNKNOWN }

internal data class RestoreTarget(val category: RestoreCategory, val site: Site? = null)

/** Counts describe the verified contents after this step, not the number of edits. */
internal data class RestoreOutcome(
    val status: RestoreStatus,
    val count: Int? = null,
    val folderCount: Int? = null,
    /** Counts on skipped rows describe the earlier step, never the reader's subsequent edits. */
    val skipped: Boolean = false,
) {
    val confirmed get() = status == RestoreStatus.RESTORED || status == RestoreStatus.MATCHING
}

/** Never retain the payload, session data, unknown input strings or storage exceptions in this report. */
internal data class RestoreReport(
    val outcomes: Map<RestoreTarget, RestoreOutcome>,
    val stoppedAt: RestoreTarget?,
    val omittedSites: Set<Site>,
    val skippedSiteCount: Int,
) {
    val complete = stoppedAt == null && outcomes.values.none {
        it.status == RestoreStatus.FAILED || it.status == RestoreStatus.UNKNOWN || it.status == RestoreStatus.NOT_ATTEMPTED
    }
    val changed = outcomes.values.any { it.status == RestoreStatus.RESTORED }
}

internal val libraryCategories = listOf(
    RestoreCategory.POST_BOOKMARKS, RestoreCategory.POOL_BOOKMARKS, RestoreCategory.READING_PROGRESS,
    RestoreCategory.ARTIST_SUBSCRIPTIONS, RestoreCategory.BROWSING_HISTORY,
)

/** A guard rejected a stale basis before making any change. */
internal class RestoreConflict : Exception()

internal class RestoreRun(val report: RestoreReport, val plan: BackupRestorePlan, val needsConfirmation: Boolean)

internal class RestoreAttempt(backup: BackupSnapshot, options: RestoreOptions, previous: RestoreReport? = null) {
    private val mode = options.mode
    private val outcomes = mutableMapOf<RestoreTarget, RestoreOutcome>()
    private var stoppedAt: RestoreTarget? = null

    init {
        for ((site, incoming) in backup.sites) {
            for (category in libraryCategories) {
                outcomes[RestoreTarget(category, site)] = pending(incoming.omits(category))
            }
            outcomes[RestoreTarget(RestoreCategory.ACCOUNT, site)] = pending(backup.accounts?.get(site) == null)
            outcomes[RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)] = pending(false)
        }
        val settingsStatus = when {
            backup.settings == null -> RestoreStatus.OMITTED
            !options.applySettings -> RestoreStatus.UNSELECTED
            else -> RestoreStatus.NOT_ATTEMPTED
        }
        outcomes[RestoreTarget(RestoreCategory.SETTINGS)] = RestoreOutcome(settingsStatus)
        outcomes[RestoreTarget(RestoreCategory.DOWNLOAD_SETTINGS)] = RestoreOutcome(settingsStatus)
        for ((target, outcome) in previous?.outcomes.orEmpty()) {
            if (outcome.confirmed) record(target, outcome.copy(skipped = true))
            if (outcome.status == RestoreStatus.UNSELECTED) record(target, outcome)
        }
    }

    fun pending(category: RestoreCategory, site: Site? = null) =
        outcomes[RestoreTarget(category, site)]?.status == RestoreStatus.NOT_ATTEMPTED

    private fun pending(omitted: Boolean) = RestoreOutcome(if (omitted) RestoreStatus.OMITTED else RestoreStatus.NOT_ATTEMPTED)

    val hasPendingPersistence get() = outcomes.any { (target, outcome) ->
        target.category != RestoreCategory.DOWNLOAD_SETTINGS && outcome.status == RestoreStatus.NOT_ATTEMPTED
    }

    val settingsConfirmed get() = outcomes.getValue(RestoreTarget(RestoreCategory.SETTINGS)).confirmed

    fun record(target: RestoreTarget, outcome: RestoreOutcome) {
        outcomes[target] = outcome
    }

    fun stop(target: RestoreTarget, outcome: RestoreOutcome = RestoreOutcome(RestoreStatus.UNKNOWN)) {
        if (stoppedAt == null) stoppedAt = target
        record(target, outcome)
    }

    fun report(summary: BackupPreviewSummary) = RestoreReport(outcomes, stoppedAt, summary.omittedSites, summary.skippedSiteIds.size)

    /** Only a readable, still-changing target needs another write or approval. */
    fun classifyRetry(plan: BackupRestorePlan) {
        val unknown = RestoreOutcome(RestoreStatus.UNKNOWN)
        // A retry must still guard matching preferences alongside any pending transaction.
        val writesPreferences = pending(RestoreCategory.SETTINGS) && plan.settings.overall in
            setOf(BackupImpactStatus.CHANGE, BackupImpactStatus.CLEAR) || plan.basis.sites.any { (site, basis) ->
                pending(RestoreCategory.SAVED_SEARCHES, site) && basis.desiredSavedSearches != null &&
                    basis.desiredSavedSearches != basis.targetSavedSearches
            }
        for ((site, basis) in plan.basis.sites) {
            for (category in libraryCategories) {
                if (!pending(category, site)) continue
                val target = RestoreTarget(category, site)
                val before = basis.library
                if (before == null || category in basis.unreadableLibrary) record(target, unknown)
                else if (before.matches(category, checkNotNull(basis.desiredLibrary))) {
                    record(target, before.outcome(category, RestoreStatus.MATCHING))
                }
            }
            if (pending(RestoreCategory.ACCOUNT, site)) {
                val target = RestoreTarget(RestoreCategory.ACCOUNT, site)
                if (!basis.credentialsReadable) record(target, unknown)
                else if (basis.localAccount == plan.backup.payload.snapshot.accounts?.get(site)) {
                    record(target, RestoreOutcome(RestoreStatus.MATCHING, 1))
                }
            }
            if (pending(RestoreCategory.SAVED_SEARCHES, site)) {
                val target = RestoreTarget(RestoreCategory.SAVED_SEARCHES, site)
                val desired = basis.desiredSavedSearches
                if (!basis.credentialsReadable || desired == null) record(target, unknown)
                else if (!writesPreferences && desired == basis.targetSavedSearches && !pending(RestoreCategory.ACCOUNT, site)) {
                    record(target, RestoreOutcome(RestoreStatus.MATCHING, desired.size))
                }
            }
        }
        if (pending(RestoreCategory.SETTINGS)) {
            val target = RestoreTarget(RestoreCategory.SETTINGS)
            when (plan.settings.overall) {
                BackupImpactStatus.UNKNOWN -> record(target, unknown)
                BackupImpactStatus.UNCHANGED -> if (!writesPreferences) record(target, RestoreOutcome(RestoreStatus.MATCHING))
                else -> Unit
            }
        }
    }

    suspend fun restoreLibrary(store: BackupRestoreStore, before: BackupSiteSnapshot, after: BackupSiteSnapshot): Boolean {
        for (category in libraryCategories) {
            val target = RestoreTarget(category, before.site)
            if (!pending(category, before.site)) continue
            if (before.matches(category, after)) {
                record(target, before.outcome(category, RestoreStatus.MATCHING))
                continue
            }
            var committed = false
            val returned = try {
                store.replaceLibrary(category, before, after, mode) { committed = true }
                true
            } catch (conflict: RestoreConflict) {
                throw conflict
            } catch (_: Exception) {
                false
            }
            if (!returned || !committed) {
                // A matching value alone could be another writer's. Reading also republishes Room state.
                val actual = try {
                    store.readLibraryForRestore(before.site, category)
                } catch (_: Exception) {
                    null
                }
                stop(target, when {
                    actual == null -> RestoreOutcome(RestoreStatus.UNKNOWN)
                    committed && actual.matches(category, after) -> actual.outcome(category, RestoreStatus.RESTORED)
                    !committed && !actual.omits(category) && actual.matchesRestoreBasis(category, before) -> actual.outcome(category, RestoreStatus.FAILED)
                    else -> RestoreOutcome(RestoreStatus.UNKNOWN)
                })
                return false
            }
            record(target, after.outcome(category, RestoreStatus.RESTORED))
        }
        return true
    }
}

internal fun BackupSiteSnapshot.omits(category: RestoreCategory): Boolean = when (category) {
    RestoreCategory.ARTIST_SUBSCRIPTIONS -> artistSubscriptions == null
    RestoreCategory.BROWSING_HISTORY -> browsingHistory == null
    else -> false
}

internal fun BackupSiteSnapshot.matchesRestoreBasis(category: RestoreCategory, other: BackupSiteSnapshot): Boolean =
    if (category == RestoreCategory.ARTIST_SUBSCRIPTIONS) {
        checkNotNull(artistSubscriptions).sameRestoreBasis(checkNotNull(other.artistSubscriptions))
    } else matches(category, other)

internal fun BackupSiteSnapshot.matches(category: RestoreCategory, other: BackupSiteSnapshot): Boolean = when (category) {
    RestoreCategory.POST_BOOKMARKS -> bookmarks == other.bookmarks
    RestoreCategory.POOL_BOOKMARKS -> poolBookmarks.sameRows(other.poolBookmarks)
    RestoreCategory.READING_PROGRESS -> readingProgress.sameRows(other.readingProgress)
    RestoreCategory.ARTIST_SUBSCRIPTIONS -> artistSubscriptions == other.artistSubscriptions
    RestoreCategory.BROWSING_HISTORY -> browsingHistory == other.browsingHistory
    else -> error("Expected library category")
}

// These repositories sort rows by timestamp on publication. The list order is not persisted.
internal fun <T> List<T>.sameRows(other: List<T>): Boolean = this == other || size == other.size && toSet().containsAll(other)

private fun BackupSiteSnapshot.outcome(category: RestoreCategory, status: RestoreStatus) = when (category) {
    RestoreCategory.POST_BOOKMARKS -> RestoreOutcome(status, bookmarks.bookmarks.size, bookmarks.folders.size)
    RestoreCategory.POOL_BOOKMARKS -> RestoreOutcome(status, poolBookmarks.size)
    RestoreCategory.READING_PROGRESS -> RestoreOutcome(status, readingProgress.size)
    RestoreCategory.ARTIST_SUBSCRIPTIONS -> RestoreOutcome(status, checkNotNull(artistSubscriptions).size)
    RestoreCategory.BROWSING_HISTORY -> RestoreOutcome(status, checkNotNull(browsingHistory).size)
    else -> error("Expected library category")
}
