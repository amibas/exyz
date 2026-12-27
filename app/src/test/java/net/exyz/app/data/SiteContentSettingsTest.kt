package net.exyz.app.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.runBlocking
import net.exyz.app.model.AppSettings
import net.exyz.app.model.Site
import net.exyz.app.model.SiteContentSettings
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.TagDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteContentSettingsTest {
    @Test fun anUpgradeOnlyRestoresOldSettingsOnThePreviousSite() = runBlocking {
        for (previous in listOf(null, Site.E621, Site.BLEP)) {
            val localKey = stringPreferencesKey("local_preferences:blep:id:27")
            val legacy = mutablePreferencesOf(
                booleanPreferencesKey("safe_only") to false,
                booleanPreferencesKey("group_tags") to false,
                booleanPreferencesKey("expand_tags") to true,
                booleanPreferencesKey("tag_counts") to false,
                booleanPreferencesKey("tag_actions") to true,
                booleanPreferencesKey("tag_colors") to false,
                localKey to "account filters",
            )
            if (previous != null) legacy[stringPreferencesKey("active_site")] = previous.id
            assertTrue(SiteContentMigration.shouldMigrate(legacy))
            val migrated = SiteContentMigration.migrate(legacy)
            val owner = previous ?: Site.E621
            val others = Site.entries - owner
            val settings = migrated.readSiteContent()
            assertEquals(SiteContentSettings(false, TagDisplay(false, true, false, true, false)), settings[owner])
            for (other in others) {
                assertTrue(settings.getValue(other).safeOnly)
                assertTrue(settings.getValue(other).tagDisplay.grouped)
            }
            assertEquals("account filters", migrated[localKey])
            assertFalse(SiteContentMigration.shouldMigrate(migrated))
        }
    }

    @Test fun independentEditsSurviveSwitchesAndAnUnrelatedGlobalChange() {
        val storage = mutablePreferencesOf()
        val first = AppSettings(siteContent = storage.readSiteContent())
        assertTrue(first.contentFor(Site.E621).safeOnly && first.contentFor(Site.BLEP).safeOnly)
        val e621Tags = TagDisplay(true, false, true, false, true)
        val blepTags = TagDisplay(false, true, false, true, false)
        val switched = first.updateContent(Site.E621) { it.copy(safeOnly = false, tagDisplay = e621Tags) }
            .copy(activeSite = Site.BLEP, demoTheme = "BLEP")
            .updateContent(Site.BLEP) { it.copy(tagDisplay = blepTags) }
        storage.writeSiteContent(switched.siteContent)
        val restored = switched.copy(siteContent = storage.toPreferences().readSiteContent())
        assertEquals(SiteContentSettings(false, e621Tags), restored.contentFor(Site.E621))
        assertEquals(SiteContentSettings(true, blepTags), restored.contentFor(Site.BLEP))
        assertEquals(SiteContentSettings(), restored.contentFor(Site.FLOOFGENS))
        assertEquals("BLEP", restored.demoTheme)
    }

    @Test fun restoringPortableSettingsWritesContentAndGuestPreferencesOnlyForIncludedSites() {
        val e621Guest = stringPreferencesKey("local_preferences:e621:")
        val blepGuest = stringPreferencesKey("local_preferences:blep:")
        val blepSignedIn = stringPreferencesKey("local_preferences:blep:id:27")
        val storage = mutablePreferencesOf(e621Guest to "clear guest", blepGuest to "keep guest", blepSignedIn to "keep signed in")
        val keptContent = SiteContentSettings(safeOnly = false, tagDisplay = TagDisplay(true, false, true, true, true))
        storage.writeSiteContent(mapOf(Site.BLEP to keptContent))
        val local = AppSettings(activeSite = Site.BLEP, siteContent = storage.readSiteContent())
        val e621Content = SiteContentSettings(safeOnly = false)
        val backup = BackupSettings.fromAppSettings(
            AppSettings(showNotes = false, siteContent = mapOf(Site.E621 to e621Content, Site.BLEP to SiteContentSettings())),
            mapOf(Site.BLEP to SitePreferences(blocked = "skip this")),
        ).copy(activeSite = null)
        val included = setOf(Site.E621)
        val restored = backup.applyTo(local, included)
        storage.writeRestoredBackupSettings(backup, restored, included)

        assertEquals(Site.BLEP, restored.activeSite)
        assertFalse(restored.showNotes)
        assertEquals(mapOf(Site.E621 to e621Content, Site.BLEP to keptContent,
            Site.FLOOFGENS to SiteContentSettings()), restored.siteContent)
        assertEquals(restored.siteContent, storage.readSiteContent())
        assertNull(storage[e621Guest])
        assertEquals("keep guest", storage[blepGuest])
        assertEquals("keep signed in", storage[blepSignedIn])
    }

    @Test fun alreadyScopedSafeModeWinsOverAnOlderGlobalValue() = runBlocking {
        val storage = mutablePreferencesOf(booleanPreferencesKey("safe_only") to false)
        storage.writeSiteContent(mapOf(Site.E621 to SiteContentSettings(safeOnly = true)))
        val migrated = SiteContentMigration.migrate(storage)
        assertTrue(migrated.readSiteContent().getValue(Site.E621).safeOnly)
    }
}
