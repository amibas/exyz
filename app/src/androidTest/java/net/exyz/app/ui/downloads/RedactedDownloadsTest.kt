package net.exyz.app.ui.downloads

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.PoolMembership
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.Site
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.navigation.AppRoute
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RedactedDownloadsTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val record = DownloadRecord(
        site = Site.E621.id, postId = 789123, filename = "private-file.png", mime = "image/png",
        sourceUrl = "https://example.org/private-media", artists = listOf("private-artist"),
        tags = listOf("private-tag"), rating = "s", location = DownloadLocation.PRIVATE,
        state = DownloadState.DONE,
    )

    @Test
    fun noConfirmedFilterAllowsCancelAndDeleteOnlyForTheActiveSite() {
        PoolGalleryFixture().use { gallery ->
            gallery.openOfflineAccount(withCache = false)
            val image = gallery.localImage(record.filename)
            gallery.seedRecords(
                record.copy(postId = 789124, state = DownloadState.QUEUED),
                record.copy(
                    localUri = image.toURI().toString(), standalone = false,
                    memberships = listOf(PoolMembership(456123, "private-chapter", 0, 1)),
                ),
                record.copy(site = Site.BLEP.id, state = DownloadState.FAILED),
            )
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            waitFor(R.string.download_queued)
            compose.onNodeWithText(context.getString(R.string.download_status_done)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.download_section_failed)).assertDoesNotExist()
            assertRedacted()
            compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
            compose.waitUntil(5_000) { gallery.storedDownloads().none { it.postId == 789124L } }
            assertTrue(image.exists())
            val delete = context.getString(R.string.download_delete)
            compose.onNodeWithText(delete).performClick()
            compose.onNodeWithText(context.getString(R.string.download_delete_title)).assertIsDisplayed()
            assertRedacted()
            compose.onNode(hasText(delete) and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5_000) { !image.exists() }
            assertEquals(Site.BLEP.id, gallery.storedDownloads().single().site)
            waitFor(R.string.download_empty_title)
            assertEquals(1L, gallery.progress().updatedAt)
        }
    }

    @Test
    fun confirmedCacheRestoresOnlyEligibleActionsAndRefusalRemovesAnOpenDialog() {
        PoolGalleryFixture().use { gallery ->
            gallery.openOfflineAccount(withCache = false)
            val image = gallery.localImage(record.filename)
            val oldImage = gallery.localImage("private-old.png")
            gallery.seedRecords(
                record.copy(localUri = image.toURI().toString(), updatedAt = 2),
                record.copy(
                    postId = 789124, filename = oldImage.name, localUri = oldImage.toURI().toString(),
                    rating = null, tags = emptyList(),
                ),
            )
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            waitFor(R.string.download_hidden)
            assertRedacted()
            gallery.openOfflineAccount()
            waitFor(R.string.pref_cached_filter)
            val more = context.getString(R.string.more_actions)
            compose.onNodeWithText(oldImage.name).assertIsDisplayed()
            compose.onAllNodesWithContentDescription(more)[1].performClick()
            val actions = listOf(
                R.string.download_view, R.string.download_open_external,
                R.string.download_share_file, R.string.download_export,
            )
            for (action in actions) compose.onNodeWithText(context.getString(action)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.download_delete)).performClick()
            compose.onNodeWithText(context.getString(R.string.cancel)).performClick()
            compose.onNodeWithText(record.filename).assertIsDisplayed()
            compose.onAllNodesWithContentDescription(more)[0].performClick()
            for (action in actions) compose.onNodeWithText(context.getString(action)).assertHasClickAction().assertIsEnabled()
            compose.onNodeWithText(context.getString(R.string.download_delete)).performClick()
            compose.onNodeWithText(context.getString(R.string.download_delete_message, record.filename)).assertIsDisplayed()
            compose.runOnIdle { gallery.denyAccess() }
            waitFor(R.string.download_hidden)
            compose.onNode(isDialog()).assertDoesNotExist()
            assertRedacted()
            compose.onNodeWithText(context.getString(R.string.denied)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.sign_in)).assertHasClickAction()
            gallery.requests.clear()
            compose.onNodeWithText(context.getString(R.string.retry)).assertIsEnabled().performClick()
            compose.waitUntil(5_000) { gallery.requests.any { "\"settings\"" in it } }
            waitFor(R.string.denied)
            assertRedacted()
            assertTrue(image.exists() && oldImage.exists())
            assertEquals(2, gallery.storedDownloads().size)
        }
    }

    @Test
    fun deletingOneRedactedPoolSelectionPreservesTheOtherOwnerAndItsReader() {
        PoolGalleryFixture().use { gallery ->
            gallery.openOfflineAccount(withCache = false)
            val image = gallery.localImage(record.filename)
            gallery.seedRecords(
                record.copy(
                    localUri = image.toURI().toString(), standalone = false,
                    memberships = listOf(
                        PoolMembership(456123, "private-first", 0, 1),
                        PoolMembership(456124, "private-second", 0, 1),
                    ),
                ),
            )
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            val delete = context.getString(R.string.download_delete)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(delete).fetchSemanticsNodes().size == 2 }
            compose.onAllNodesWithText(delete)[0].performClick()
            assertRedacted()
            compose.onNode(hasText(delete) and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5_000) { gallery.storedDownloads().single().memberships.size == 1 }
            val remaining = gallery.storedDownloads().single().memberships.single()
            assertTrue(image.exists())
            gallery.openOfflineAccount()
            waitFor(R.string.pref_cached_filter)
            compose.onNodeWithText(remaining.poolName!!).assertIsDisplayed().performClick()
            val number = context.getString(R.string.artwork_page_number, 1, 1)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(number).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(number).assertIsDisplayed()
            compose.waitUntil(8_000) { gallery.progress(remaining.poolId) != null }
            val progress = requireNotNull(gallery.progress(remaining.poolId))
            assertEquals(remaining.poolId, progress.poolId)
            assertEquals(789123L, progress.lastPostId)
            assertEquals(0, progress.lastPageIndex)
            assertEquals(1, progress.totalPosts)
            assertTrue(progress.completed)
            assertEquals(1L, gallery.progress().updatedAt)
        }
    }

    @Test
    fun staleDetailsClickDuringAccountSwitchCannotLeaveTheManagementRoute() {
        PoolGalleryFixture().use { gallery ->
            val image = gallery.localImage(record.filename)
            gallery.seedRecords(record.copy(localUri = image.toURI().toString()))
            compose.setContent { gallery.Show(AppRoute.Downloads) }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(record.filename).fetchSemanticsNodes().isNotEmpty() }
            val click = compose.onNodeWithText(record.filename).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            compose.runOnIdle {
                gallery.switchToUnconfirmedAccount()
                click()
            }
            waitFor(R.string.download_hidden)
            assertRedacted()
            gallery.openOfflineAccount()
            waitFor(R.string.pref_cached_filter)
            compose.onNodeWithText(record.filename).assertIsDisplayed()
            assertTrue(image.exists())
            assertEquals(1L, gallery.progress().updatedAt)
        }
    }

    @Test
    fun legacyPermissionGrantCannotRestartAHiddenTransferAfterAnAccountSwitch() {
        PoolGalleryFixture().use { gallery ->
            val permission = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry get() = this
                var pending: Int? = null
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    check(contract is ActivityResultContracts.RequestPermission)
                    check(input == android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    pending = requestCode
                }
                fun grant() {
                    gallery.storagePermissionRequired = false
                    dispatchResult(checkNotNull(pending), true)
                    pending = null
                }
            }
            gallery.storagePermissionRequired = true
            gallery.seedRecords(record.copy(location = DownloadLocation.DOWNLOADS, state = DownloadState.FAILED))
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides permission) { gallery.Show(AppRoute.Downloads) }
            }
            fun retry() {
                waitFor(R.string.download_failed)
                compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).performClick()
                compose.onNodeWithText(context.getString(R.string.download_retry)).performClick()
            }
            retry()
            compose.runOnIdle {
                gallery.switchToUnconfirmedAccount()
                permission.grant()
            }
            waitFor(R.string.download_hidden)
            compose.onNodeWithText(context.getString(R.string.download_section_failed)).assertIsDisplayed()
            assertRedacted()
            assertEquals(DownloadState.FAILED, gallery.storedDownloads().single().state)
            gallery.storagePermissionRequired = true
            gallery.openOfflineAccount()
            retry()
            compose.runOnIdle { permission.grant() }
            waitFor(R.string.download_queued)
            assertEquals(DownloadState.QUEUED, gallery.storedDownloads().single().state)
        }
    }

    private fun waitFor(label: Int) {
        val text = context.getString(label)
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun assertRedacted() {
        val firstRow = context.getString(R.string.download_number, 1)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(firstRow).fetchSemanticsNodes().isNotEmpty() }
        val secrets = Regex("private-|78912[34]|45612[34]")
        for (unmerged in listOf(true, false)) {
            compose.onAllNodes(SemanticsMatcher("identifying download semantics") { node ->
                val config = node.config
                listOfNotNull(
                    config.getOrNull(SemanticsProperties.Text),
                    config.getOrNull(SemanticsProperties.EditableText),
                    config.getOrNull(SemanticsProperties.ContentDescription),
                    config.getOrNull(SemanticsProperties.StateDescription),
                    config.getOrNull(SemanticsActions.OnClick)?.label,
                    config.getOrNull(SemanticsActions.OnLongClick)?.label,
                ).any { secrets.containsMatchIn(it.toString()) }
            }, useUnmergedTree = unmerged).assertCountEquals(0)
        }
        compose.onNodeWithText(firstRow).assertHasNoClickAction()
        compose.onNodeWithContentDescription(context.getString(R.string.more_actions)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.search_downloads)).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        val hiddenActions = listOf(
            R.string.download_open_external, R.string.download_share_file, R.string.download_view,
            R.string.download_export, R.string.download_pool_read, R.string.download_view_details,
            R.string.download_refresh_notes, R.string.download_retry,
        )
        for (action in hiddenActions) {
            compose.onNodeWithText(context.getString(action)).assertDoesNotExist()
        }
    }
}
