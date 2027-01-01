package net.exyz.app.data

import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.AppSettings
import net.exyz.app.model.ArtistSubscription
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.BrowsingHistoryEntry
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.DownloadPreferences
import net.exyz.app.model.FullscreenOrientation
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.model.ImageQuality
import net.exyz.app.model.MediaPreferences
import net.exyz.app.model.PoolBookmark
import net.exyz.app.model.Post
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.ReadingProgress
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.TagDisplay
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.model.VideoQuality
import net.exyz.app.model.VideoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class BackupCodecTest {
    @Test
    fun individualReadsRoundTripWithoutAdvancingTheLegacyBaselineOrExportingMembership() {
        val artist = ArtistSubscription(Site.E621, "artist", 30, 100, setOf(103L, 101L)).apply {
            generation = "local-generation"
        }
        val sites = Site.entries.associateWith { site ->
            BackupSiteSnapshot(site, artistSubscriptions = listOfNotNull(artist.takeIf { it.site == site }))
        }
        val payload = BackupPayload(123, BackupSnapshot(sites))
        val raw = encodeBackup(payload)
        assertEquals(payload, decodeBackup(raw))
        assertFalse(raw.contains(artist.generation))
        val password = "test phrase".toCharArray()
        try {
            val encrypted = encodeBackup(payload, password)
            assertFalse(encrypted.contains("readPostIds"))
            assertEquals(payload.copy(encrypted = true), decodeBackup(encrypted, password))
        } finally {
            password.fill('\u0000')
        }
        for (invalid in listOf("null", "{}", "[0]", "[99]", "[101.5]", "[\"102\"]", "[9223372036854775808]")) {
            assertThrows(BackupException.MalformedBackup::class.java) {
                decodeBackup(raw.replace("[101,103]", invalid))
            }
        }
    }

    @Test
    fun twoSiteReaderSkipsFloofgensAcrossEveryV1Field() {
        val known = setOf(Site.E621, Site.BLEP)
        val sites = Site.entries.associateWith { BackupSiteSnapshot(it, savedSearches = listOf(it.id)) }
        val accounts = Site.entries.associateWith { BackupAccount(it, it.id, "key") }
        val settings = BackupSettings.fromAppSettings(
            AppSettings(activeSite = Site.FLOOFGENS, siteContent = Site.entries.associateWith { SiteContentSettings(safeOnly = false) }),
            Site.entries.associateWith { SitePreferences(blocked = it.id) },
        )
        val password = "test phrase".toCharArray()
        try {
            val raw = encodeBackup(BackupPayload(123, BackupSnapshot(sites = sites, settings = settings, accounts = accounts)), password)
            val decoded = decodeBackup(raw, password, known)
            assertEquals(1, decoded.schemaVersion)
            assertEquals(sites.filterKeys { it in known }, decoded.snapshot.sites)
            assertEquals(accounts.filterKeys { it in known }, decoded.snapshot.accounts)
            val restored = checkNotNull(decoded.snapshot.settings)
            assertEquals(settings.siteContent.filterKeys { it in known }, restored.siteContent)
            assertEquals(settings.guestPreferences.filterKeys { it in known }, restored.guestPreferences)
            assertNull(restored.activeSite)
            assertEquals(setOf("floofgens"), summarizeBackup(decoded).skippedSiteIds)
        } finally {
            password.fill('\u0000')
        }
        val plaintext = plaintextBackup(backupObject(
            "sites" to BackupJsonObject(sites.mapKeys { it.key.id }.mapValues { encodeSiteSnapshot(it.value.site, it.value) }),
            "accounts" to backupObject("floofgens" to backupObject("username" to "reader", "key" to "key", "accountId" to null)),
            "settings" to settings.toBackupJson(),
        ))
        assertThrows(BackupException.PassphraseRequiredForAccounts::class.java) { decodeBackup(plaintext, knownSites = known) }
    }

    @Test
    fun decodedAndAppliedSettingsUseTheSameBoundsForGlobalAndPageDisplays() {
        val original = AppSettings(recentSearches = listOf("keep local search"))
        val settings = BackupSettings.fromAppSettings(original.copy(
            cornerRadiusScale = 9f,
            downloadPreferences = DownloadPreferences(maxConcurrent = 4, location = DownloadLocation.MOVIES, wifiOnly = true),
            galleryDisplay = GalleryDisplaySettings(columns = -4, imageHeightPercent = 0, pageSize = 1),
            galleryPageDisplays = mapOf(
                GalleryPage.HISTORY to GalleryPageDisplay(false, GalleryDisplaySettings(columns = 100, imageHeightPercent = -5, pageSize = 999)),
            ),
            playbackVolume = -1f,
            playbackLastVolume = 5f,
        ))
        val encoded = encodeBackup(BackupPayload(123, BackupSnapshot(settings = settings)))
        val decoded = checkNotNull(decodeBackup(encoded).snapshot.settings)
        assertEquals(1.5f, decoded.cornerRadiusScale, 0f)
        assertEquals(DownloadPreferences(3, DownloadLocation.MOVIES, wifiOnly = true), decoded.download)
        assertEquals(GalleryDisplaySettings(columns = 0, imageHeightPercent = 70, pageSize = 20), decoded.galleryDisplays.global)
        assertEquals(GalleryDisplaySettings(columns = 8, imageHeightPercent = 70, pageSize = 100), decoded.galleryDisplays.forPage(GalleryPage.HISTORY))
        assertEquals(0f, decoded.playbackVolume, 0f)
        assertEquals(1f, decoded.playbackLastVolume, 0f)

        val applied = settings.applyTo(original)
        assertEquals(decoded.galleryDisplays.global, applied.galleryDisplay)
        assertEquals(decoded.galleryDisplays.pages, applied.galleryPageDisplays)
        assertEquals(decoded.download, applied.downloadPreferences)
        assertEquals(1.5f, applied.cornerRadiusScale, 0f)
        assertEquals(0f, applied.playbackVolume, 0f)
        assertEquals(1f, applied.playbackLastVolume, 0f)
        assertEquals(listOf("keep local search"), applied.recentSearches)
        val oppositeBounds = settings.copy(cornerRadiusScale = -1f, playbackVolume = 10f, playbackLastVolume = -1f).applyTo(original)
        assertEquals(0f, oppositeBounds.cornerRadiusScale, 0f)
        assertEquals(1f, oppositeBounds.playbackVolume, 0f)
        assertEquals(0.01f, oppositeBounds.playbackLastVolume, 0f)
    }

    @Test
    fun blankAccountIdFallsBackToTheUsernameScope() {
        val blank = BackupAccount(Site.E621, "SomeUser", "test-key", " \t ")
        val passphrase = "test phrase".toCharArray()
        try {
            val encoded = encodeBackup(BackupPayload(123, BackupSnapshot(accounts = mapOf(Site.E621 to blank))), passphrase)
            val account = checkNotNull(decodeBackup(encoded, passphrase).snapshot.accounts?.get(Site.E621))
            assertNull(account.accountId)
            assertEquals("someuser", account.toCredentials().accountScope())
            assertEquals("someuser", blank.toCredentials().accountScope())
        } finally {
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun plaintextRoundTripPreservesAllSitesAndExportMetadata() {
        val snapshot = BackupSnapshot(sites = mapOf(
            Site.E621 to BackupSiteSnapshot(Site.E621, savedSearches = listOf("green \"eyes\"\n雪")),
            Site.BLEP to BackupSiteSnapshot(Site.BLEP, savedSearches = listOf("cat \\ dog 🐾")),
            Site.FLOOFGENS to BackupSiteSnapshot(Site.FLOOFGENS, savedSearches = listOf("fox")),
        ))
        val payload = BackupPayload(exportedAt = 1_800_000_000_123L, snapshot = snapshot)
        val raw = encodeBackup(payload)

        assertEquals(BackupFileInfo(1, 1_800_000_000_123L, false), inspectBackup(raw))
        assertEquals(payload, decodeBackup(raw))
    }

    @Test
    fun olderVersionOneBackupDecodesOnlyTheSitesItContains() {
        val raw = """{
            "schemaVersion":1,"exportedAt":100,"encrypted":false,
            "payload":{"sites":{"e621":{
                "bookmarkFolders":[],"postBookmarks":[],"poolBookmarks":[],"readingProgress":[],
                "artistSubscriptions":[],"savedSearches":["cat"]
            }}}
        }"""

        val decoded = decodeBackup(raw)
        assertEquals(mapOf(Site.E621 to BackupSiteSnapshot(Site.E621, savedSearches = listOf("cat"))), decoded.snapshot.sites)
    }

    @Test
    fun newerEncryptedBackupSkipsUnknownSitesInEverySiteKeyedField() {
        val known = Site.E621
        val portable = BackupSettings.fromAppSettings(
            AppSettings(showNotes = false, siteContent = mapOf(known to SiteContentSettings(safeOnly = false))),
            mapOf(known to SitePreferences(blocked = "cat")),
        ).toBackupJson()
        val settings = BackupJsonObject(portable.entries + mapOf(
            "activeSite" to "future-active",
            "siteContent" to BackupJsonObject(portable.objectField("siteContent").entries + ("future-content" to backupObject())),
            "guestPreferences" to BackupJsonObject(portable.objectField("guestPreferences").entries + ("future-guest" to backupObject())),
        ))
        val account = BackupAccount(known, "imported", "test-key")
        val knownSite = BackupSiteSnapshot(known, savedSearches = listOf("restore me"))
        val body = backupObject(
            "sites" to backupObject(known.id to encodeSiteSnapshot(known, knownSite), "future-site" to backupObject("novelField" to 1)),
            "accounts" to backupObject(
                known.id to backupObject("username" to account.username, "key" to account.key, "accountId" to null),
                "future-site" to backupObject(), "future-account" to backupObject(),
            ),
            "settings" to settings,
        )
        val passphrase = "test phrase".toCharArray()
        val decoded = try {
            val raw = writeBackupJson(encryptBackup(BackupFileInfo(1, 100, true), body, passphrase))
            decodeBackup(raw, passphrase)
        } finally {
            passphrase.fill('\u0000')
        }

        assertEquals(mapOf(known to knownSite), decoded.snapshot.sites)
        assertEquals(mapOf(known to account), decoded.snapshot.accounts)
        val decodedSettings = checkNotNull(decoded.snapshot.settings)
        assertEquals(mapOf(known to SiteContentSettings(safeOnly = false)), decodedSettings.siteContent)
        assertEquals(mapOf(known to SitePreferences(blocked = "cat")), decodedSettings.guestPreferences)
        assertNull(decodedSettings.activeSite)
        val applied = decodedSettings.applyTo(AppSettings(activeSite = Site.BLEP))
        assertEquals(Site.BLEP, applied.activeSite)
        assertFalse(applied.showNotes)
        val skipped = setOf("future-site", "future-account", "future-content", "future-guest", "future-active")
        assertEquals(skipped, decoded.skippedSiteIds)
        val summary = summarizeBackup(decoded)
        assertEquals(skipped, summary.skippedSiteIds)
        assertEquals(setOf(Site.BLEP, Site.FLOOFGENS), summary.omittedSites)
        assertEquals(mapOf(known to BackupItemCounts(savedSearches = 1, accounts = 1)), summary.perSite)
    }

    @Test
    fun signedInAccountsRequirePassphraseAndTravelInsideAuthenticatedPayload() {
        val accounts = mapOf(
            Site.E621 to BackupAccount(Site.E621, "one", "secret-one"),
            Site.BLEP to BackupAccount(Site.BLEP, "two", "secret-two", "0012"),
        )
        val payload = BackupPayload(100, BackupSnapshot(accounts = accounts))
        assertThrows(BackupException.PassphraseRequiredForAccounts::class.java) { encodeBackup(payload) }
        assertThrows(BackupException.PassphraseRequiredForAccounts::class.java) { encodeBackup(payload, charArrayOf()) }

        val passphrase = "雪 🐾 passphrase".toCharArray()
        val raw = encodeBackup(payload, passphrase)
        assertFalse(raw.contains("secret-one"))
        assertFalse(raw.contains("secret-two"))
        assertFalse(raw.contains("\"sites\""))
        assertEquals(BackupFileInfo(1, 100, true), inspectBackup(raw))
        assertThrows(BackupException.PassphraseRequired::class.java) { decodeBackup(raw) }
        assertEquals(payload.copy(encrypted = true), decodeBackup(raw, passphrase))
    }

    @Test
    fun backupTransfersPortableSettingsAndAllLibrariesWithoutLocalCaches() {
        val settings = AppSettings(
            activeSite = Site.BLEP, themeMode = 1, demoTheme = "BLEP", cornerRadiusScale = 0.75f,
            bottomBarBlur = true, bottomBarShowLabels = false, showBottomBar = false, showNotes = false,
            predictiveBackAnimation = false, recordBrowsingHistory = false, checkUpdatesOnStartup = true,
            downloadPreferences = DownloadPreferences(5, DownloadLocation.MOVIES, true, false, false),
            mediaPreferences = MediaPreferences(ImageQuality.PREVIEW, VideoQuality.P480, FullscreenOrientation.SYSTEM),
            galleryDisplay = GalleryDisplaySettings(
                GalleryLayoutMode.GRID, 5, 130, true, 60, true, false, true, ThumbnailTitleMode.ID,
                true, false, true, false, ActionPlacement.IMAGE, ActionPlacement.HIDDEN,
            ),
            galleryPageDisplays = mapOf(
                GalleryPage.HISTORY to GalleryPageDisplay(false, GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST)),
                GalleryPage.BOOKMARKS to GalleryPageDisplay(),
            ),
            siteContent = mapOf(
                Site.E621 to SiteContentSettings(false, TagDisplay(false, true, false, true, false)),
                Site.BLEP to SiteContentSettings(true, TagDisplay(true, false, true, false, true)),
                Site.FLOOFGENS to SiteContentSettings(safeOnly = false),
            ),
            recentSearches = listOf("recent-secret"), savedSearches = listOf("legacy-saved-secret"),
            guestPreferences = "legacy-guest-secret", siteRevisions = mapOf(Site.E621.origin to "local-consent"),
            playbackLoop = true, playbackVolume = 0.4f, playbackLastVolume = 0.65f,
        )
        val guests = mapOf(
            Site.E621 to SitePreferences(
                avatar = 123, about = "about", artInfo = "art", blocked = "dog\n-cat", blockAuthors = true,
                safe = true, threshold = -40, hideComments = true, collapseDescription = true, showStats = false,
            ),
            Site.BLEP to SitePreferences(blocked = "bird\r\ncat"),
        )
        val sites = Site.entries.associateWith { site ->
            val post = backupTestPost(site, id = 9_007_199_254_740_993L)
            val folder = BookmarkFolder(site, "shared-id", "Art", 10L)
            BackupSiteSnapshot(
                site = site,
                bookmarks = BookmarkLibrarySnapshot(site, listOf(folder), listOf(PostBookmark(post, folder.folderId))),
                poolBookmarks = listOf(PoolBookmark(site, 1, "Pool", "Description", "series", 32, null, 100, 300, "safe")),
                readingProgress = listOf(ReadingProgress(site, 1, post.id, 4, 32, false, 500)),
                artistSubscriptions = listOf(ArtistSubscription(site, "artist", 30, post.id, setOf(post.id + 2, Long.MAX_VALUE))),
                browsingHistory = listOf(BrowsingHistoryEntry(site, post, 900)),
                savedSearches = listOf("query " + site.id),
            )
        }
        val payload = BackupPayload(123, BackupSnapshot(sites = sites, settings = BackupSettings.fromAppSettings(settings, guests)))
        val raw = encodeBackup(payload)
        val decoded = decodeBackup(raw)
        assertEquals(payload, decoded)
        assertEquals(guests, decoded.snapshot.settings?.guestPreferences)
        assertEquals(settings, decoded.snapshot.settings?.applyTo(AppSettings(
            recentSearches = settings.recentSearches, savedSearches = settings.savedSearches,
            guestPreferences = settings.guestPreferences, siteRevisions = settings.siteRevisions,
        )))
        for (excluded in listOf("recentSearches", "recent-secret", "legacy-saved-secret", "legacy-guest-secret",
            "local-consent", "downloads", "offline_notes", "offlineNotes", "treeUri", "favorited",
            "skippedUpdateVersion", "lastUpdateCheckAtMillis", "lastUpdateEtag",
            "cachedUpdateReleaseJson", "updateRateLimitResetAtMillis",
            "skipped_update_version", "last_update_check_at_millis", "last_update_etag",
            "cached_update_release_json", "update_rate_limit_reset_at_millis",
            "pendingInstallTag", "pendingInstallApkPath", "pendingInstallAwaitingPermission",
            "pending_install_tag", "pending_install_apk_path", "pending_install_awaiting_permission")) {
            assertFalse("Unexpected portable field or value: $excluded", raw.contains("\"$excluded\""))
        }
        assertFalse(AppSettings().checkUpdatesOnStartup)
    }

    @Test
    fun optionalEncryptionRejectsWrongPassphrasesAndTamperedEnvelopeValues() {
        val payload = BackupPayload(100, BackupSnapshot())
        val passphrase = "passphrase".toCharArray()
        val raw = encodeBackup(payload, passphrase)
        val another = encodeBackup(payload, passphrase)
        assertEquals(payload.copy(encrypted = true), decodeBackup(raw, passphrase))
        assertNotEquals(envelopeString(raw, "salt"), envelopeString(another, "salt"))
        assertNotEquals(envelopeString(raw, "iv"), envelopeString(another, "iv"))
        assertThrows(BackupException.WrongPassphraseOrTampered::class.java) {
            decodeBackup(raw, "wrong passphrase".toCharArray())
        }

        for ((field, mutateLastByte) in listOf("ciphertext" to false, "ciphertext" to true, "iv" to false, "salt" to false)) {
            val value = envelopeString(raw, field)
            val bytes = Base64.getDecoder().decode(value)
            val index = if (mutateLastByte) bytes.lastIndex else 0
            bytes[index] = (bytes[index].toInt() xor 1).toByte()
            val modified = raw.replace(value, Base64.getEncoder().encodeToString(bytes))
            assertThrows(BackupException.WrongPassphraseOrTampered::class.java) { decodeBackup(modified, passphrase) }
        }
        val header = raw.replace("\"exportedAt\":100", "\"exportedAt\":101")
        assertEquals(101L, inspectBackup(header).exportedAt)
        assertThrows(BackupException.WrongPassphraseOrTampered::class.java) { decodeBackup(header, passphrase) }
        val iterations = requireNotNull(Regex("\"iterations\":(\\d+)").find(raw)).groupValues[1].toInt()
        assertTrue(iterations >= 210_000)
        val otherIterations = raw.replace("\"iterations\":$iterations", "\"iterations\":" + (iterations + 1))
        assertThrows(BackupException.WrongPassphraseOrTampered::class.java) { decodeBackup(otherIterations, passphrase) }
        assertThrows(BackupException.MalformedBackup::class.java) {
            decodeBackup(raw.replace("\"encrypted\":true", "\"encrypted\":false"), passphrase)
        }
    }

    @Test
    fun schemaErrorsAndPlaintextAccountsAreRejectedBeforeRestore() {
        val raw = encodeBackup(BackupPayload(100, BackupSnapshot()))
        val future = raw.replace("\"schemaVersion\":1", "\"schemaVersion\":2")
        assertEquals(2, assertThrows(BackupException.UnsupportedSchemaVersion::class.java) { inspectBackup(future) }.schemaVersion)
        assertThrows(BackupException.UnsupportedSchemaVersion::class.java) { decodeBackup(future) }
        val malformed = listOf(
            "[", raw + "{}", raw.dropLast(1),
            raw.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
            raw.replace("\"exportedAt\":100", "\"exportedAt\":\"100\""),
            raw.replace("\"exportedAt\":100", "\"exportedAt\":0100"),
            raw.replace("\"exportedAt\":100", "\"exportedAt\":1.0"),
            raw.replace("\"savedSearches\":[]", "\"savedSearches\":[\"\\u+123\"]"),
            raw.replace("\"savedSearches\":[]", "\"savedSearches\":[\"line\nbreak\"]"),
            raw.replace("\"savedSearches\":[]", "\"savedSearches\":[" + "[".repeat(64) + "]".repeat(64) + "]"),
        )
        for (file in malformed) assertThrows(BackupException.MalformedBackup::class.java) { decodeBackup(file) }

        val plaintextAccount = raw.replace("\"payload\":{", "\"payload\":{\"accounts\":{\"e621\":{\"username\":\"u\",\"key\":\"k\",\"accountId\":null}},")
        assertThrows(BackupException.PassphraseRequiredForAccounts::class.java) { decodeBackup(plaintextAccount, "passphrase".toCharArray()) }
    }

    @Test
    fun plaintextAccountsAreRejectedBeforeAnUnknownSiteOrItsValueIsParsed() {
        val sites = backupObject("future" to backupObject())
        val account = backupObject("username" to "imported", "key" to "test-key", "accountId" to null)
        for (entry in listOf(account, emptyList<String>())) {
            val raw = plaintextBackup(backupObject("sites" to sites, "accounts" to backupObject("future" to entry)))
            assertThrows(BackupException.PassphraseRequiredForAccounts::class.java) { decodeBackup(raw) }
        }
    }

    @Test
    fun missingPredictiveBackAnimationDefaultsOnButInvalidValuesAreRejected() {
        val fields = BackupSettings.fromAppSettings(AppSettings()).toBackupJson().entries - "predictiveBackAnimation"
        fun decode(settings: Map<String, Any?>) = decodeBackup(plaintextBackup(backupObject(
            "sites" to backupObject(), "settings" to BackupJsonObject(settings),
        )))
        assertTrue(checkNotNull(decode(fields).snapshot.settings).predictiveBackAnimation)
        assertThrows(BackupException.MalformedBackup::class.java) {
            decode(fields + ("predictiveBackAnimation" to "false"))
        }
    }

    @Test
    fun unknownSiteEntriesMustStillHaveTheVersionOneJsonShapes() {
        val data = encodeSiteSnapshot(Site.E621, BackupSiteSnapshot(Site.E621))
        val portable = BackupSettings.fromAppSettings(AppSettings()).toBackupJson()
        val knownSites = backupObject(Site.E621.id to data)
        val cases = listOf(
            backupObject("sites" to backupObject(Site.E621.id to data, "future" to emptyList<String>())),
            backupObject("sites" to knownSites, "settings" to BackupJsonObject(portable.entries + ("activeSite" to 2))),
            backupObject("sites" to knownSites, "settings" to BackupJsonObject(portable.entries + ("siteContent" to backupObject("future" to null)))),
            backupObject("sites" to knownSites, "settings" to BackupJsonObject(portable.entries + ("guestPreferences" to backupObject("future" to false)))),
        )
        for (body in cases) assertThrows(BackupException.MalformedBackup::class.java) { decodeBackup(plaintextBackup(body)) }
        val passphrase = "test phrase".toCharArray()
        try {
            val body = backupObject("sites" to knownSites, "accounts" to backupObject("future" to "invalid"))
            val encrypted = writeBackupJson(encryptBackup(BackupFileInfo(1, 100, true), body, passphrase))
            assertThrows(BackupException.MalformedBackup::class.java) { decodeBackup(encrypted, passphrase) }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun archiveWithoutKnownSitesIsUsefulOnlyWhenItContainsValidPortableSettings() {
        val sites = backupObject("future" to backupObject())
        for (body in listOf(backupObject("sites" to sites), backupObject("sites" to sites, "settings" to backupObject()))) {
            assertThrows(BackupException.MalformedBackup::class.java) { decodeBackup(plaintextBackup(body)) }
        }
        val portable = BackupSettings.fromAppSettings(AppSettings(showNotes = false)).toBackupJson()
        val decoded = decodeBackup(plaintextBackup(backupObject("sites" to sites, "settings" to portable)))
        assertTrue(decoded.snapshot.sites.isEmpty())
        assertFalse(checkNotNull(decoded.snapshot.settings).showNotes)
    }

    private fun plaintextBackup(body: BackupJsonObject) = writeBackupJson(backupObject(
        "schemaVersion" to 1, "exportedAt" to 100, "encrypted" to false, "payload" to body,
    ))

    private fun envelopeString(raw: String, key: String): String =
        requireNotNull(Regex("\"$key\":\"([^\"]+)\"").find(raw)).groupValues[1]

    @Test
    fun previewIdentifiesIncludedCategoriesAndCountsEachSiteIndependently() {
        val account = BackupAccount(Site.BLEP, "user", "key", "87")
        val e621Post = backupTestPost(Site.E621)
        val blepPost = backupTestPost(Site.BLEP)
        val snapshot = BackupSnapshot(
            sites = mapOf(
                Site.E621 to BackupSiteSnapshot(
                    Site.E621, savedSearches = listOf("one"),
                    bookmarks = BookmarkLibrarySnapshot(Site.E621, bookmarks = listOf(PostBookmark(e621Post))),
                    artistSubscriptions = listOf(ArtistSubscription(Site.E621, "artist", 99)),
                    browsingHistory = listOf(BrowsingHistoryEntry(Site.E621, e621Post, 40)),
                ),
                Site.BLEP to BackupSiteSnapshot(
                    Site.BLEP, savedSearches = listOf("one", "two"),
                    bookmarks = BookmarkLibrarySnapshot(
                        Site.BLEP, listOf(BookmarkFolder(Site.BLEP, "folder", "Blep", 52)),
                        listOf(PostBookmark(blepPost, "folder")),
                    ),
                    poolBookmarks = listOf(PoolBookmark(Site.BLEP, 1, "Pool", "", "series", 2, "cover", 2, 4)),
                    readingProgress = listOf(ReadingProgress(Site.BLEP, 1, null, 5, 6, true, 5)),
                    browsingHistory = emptyList(),
                ),
                Site.FLOOFGENS to BackupSiteSnapshot(Site.FLOOFGENS, browsingHistory = emptyList()),
            ),
            settings = BackupSettings.fromAppSettings(AppSettings()),
            accounts = mapOf(Site.BLEP to account),
        )
        val passphrase = "passphrase".toCharArray()
        val summary = summarizeBackup(decodeBackup(encodeBackup(BackupPayload(321, snapshot), passphrase), passphrase))
        assertEquals(BackupPreviewSummary(
            schemaVersion = 1, exportedAt = 321, encrypted = true,
            includesSettings = true, includesBrowsingHistory = true, includesAccounts = true,
            perSite = mapOf(
                Site.E621 to BackupItemCounts(postBookmarks = 1, artistSubscriptions = 1, browsingHistory = 1, savedSearches = 1),
                Site.BLEP to BackupItemCounts(postBookmarks = 1, bookmarkFolders = 1, poolBookmarks = 1,
                    readingProgress = 1, savedSearches = 2, accounts = 1),
                Site.FLOOFGENS to BackupItemCounts(),
            ),
            totals = BackupItemCounts(2, 1, 1, 1, 1, 1, 3, 1),
            omittedSites = emptySet(), skippedSiteIds = emptySet(),
        ), summary)

        val omitted = summarizeBackup(decodeBackup(encodeBackup(BackupPayload(321, BackupSnapshot()))))
        assertFalse(omitted.includesSettings)
        assertFalse(omitted.includesAccounts)
        assertFalse(omitted.includesBrowsingHistory)
        assertEquals(BackupItemCounts(), omitted.totals)
        val emptyHistory = BackupSnapshot(sites = Site.entries.associateWith { BackupSiteSnapshot(it, browsingHistory = emptyList()) })
        val preview = summarizeBackup(decodeBackup(encodeBackup(BackupPayload(321, emptyHistory))))
        assertTrue(preview.includesBrowsingHistory)
        assertEquals(0, preview.totals.browsingHistory)
    }
}

internal fun backupTestPost(site: Site, id: Long = 7, description: String = "description") = Post(
    id = id,
    preview = "https://example.test/preview",
    sample = "https://example.test/sample",
    original = "https://example.test/original",
    video = "https://example.test/video",
    videoSources = listOf(VideoSource("mp4", "https://example.test/mp4", 320, 180, "avc", 1L shl 35)),
    ext = "mp4",
    width = 1920,
    height = 1080,
    score = -3,
    favorites = 123,
    rating = "s",
    artists = listOf("artist"),
    tags = listOf("tag", "control\u0000/雪🐾"),
    description = description,
    favorited = false,
    tagGroups = mapOf("artist" to 1, "tag" to 0),
    uploaderId = 3,
    uploaderName = "uploader",
    poolIds = listOf(4, 5),
    parentId = 2,
    childIds = listOf(13),
    relationshipsKnown = true,
    site = site,
    hasNotes = true,
)
