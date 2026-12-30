package net.exyz.app.ui.downloads

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.R
import net.exyz.app.data.AndroidDownloadStore
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.DownloadCoordinator
import net.exyz.app.data.DownloadRecord
import net.exyz.app.data.DownloadState
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PoolMembership
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.toLocalPost
import net.exyz.app.model.DownloadLocation
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import net.exyz.app.state.DownloadFilter
import net.exyz.app.state.SiteSession
import net.exyz.app.ui.PoolGalleryFixture
import net.exyz.app.ui.about.TestPreferencesDataStore
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.post.DownloadButton
import net.exyz.app.ui.theme.ExyzTheme
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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

    @Test
    fun policyTighteningDuringExternalUriResolutionBlocksOpenAndShareIntents() {
        val dir = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
            .resolve("Exyz")
            .apply { mkdirs() }
        val file = File.createTempFile("redacted-open-", ".png", dir)
        val item = record.copy(filename = file.name, ext = "png", localUri = file.toURI().toString())
        val entered = AtomicReference(CountDownLatch(1))
        val resume = AtomicReference(CountDownLatch(1))
        val rejected = AtomicReference(CountDownLatch(1))
        val pause = AtomicBoolean(false)
        val intents = ConcurrentLinkedQueue<Intent>()
        val appContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = context.cacheDir.resolve(file.name).also { it.mkdirs() }
            override fun getSharedPreferences(key: String, mode: Int) = context.getSharedPreferences(file.name, mode)
            override fun getPackageName(): String {
                if (Looper.myLooper() != Looper.getMainLooper() && pause.compareAndSet(true, false)) {
                    val gate = resume.get()
                    entered.get().countDown()
                    check(gate.await(8, TimeUnit.SECONDS))
                }
                return context.packageName
            }
            override fun startActivity(intent: Intent) {
                intents.add(intent)
            }
        }
        val db = Room.inMemoryDatabaseBuilder(appContext, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            file.outputStream().use { out ->
                Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            val bytes = file.readBytes()
            val settings = SettingsRepository(TestPreferencesDataStore(), scope)
            val native = NativeClient(object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String =
                    error("Unexpected site request: $opJson")
                override fun cancel(requestId: Long) = Unit
            })
            val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
            val downloads = DownloadCoordinator(appContext, db, settings, OkHttpClient(), native, scope)
            val store = AndroidDownloadStore(appContext, db, settings)
            runBlocking {
                check(store.save(listOf(item)))
                downloads.initialize()
            }
            val before = runBlocking { store.load() }
            val allowedPrefs = SitePreferences(id = 1, name = "guest", safe = true, blocked = "")
            val snackbar = SnackbarHostState()
            var showButton by mutableStateOf(false)
            compose.runOnIdle { session.preferences.restoreGuest(allowedPrefs) }
            compose.setContent {
                val policy by session.poolPolicies.collectAsStateWithLifecycle(session.poolReadingPolicy())
                val epoch by session.sessionEpoch.collectAsStateWithLifecycle()
                val displayPolicy = policy.copy(offlineOnly = true)
                ExyzTheme {
                    if (showButton) {
                        DownloadButton(
                            post = item.toLocalPost(),
                            downloads = downloads,
                            defaultLocation = DownloadLocation.PRIVATE,
                            loadPool = { error("No Pool") },
                            loadRelated = { error("No metadata") },
                            policy = displayPolicy,
                            canReadOffline = { current ->
                                session.canReadOffline(current).also { allowed -> if (!allowed) rejected.get().countDown() }
                            },
                        )
                    } else {
                        DownloadsScreen(
                            site = Site.E621,
                            downloadCoordinator = downloads,
                            filter = DownloadFilter(),
                            policy = displayPolicy,
                            snackbar = snackbar,
                            onOpenDetails = {},
                            onOpenPool = { _, _ -> },
                            accessCurrent = {
                                session.isPolicyCurrent(epoch, displayPolicy).also { current ->
                                    if (!current) rejected.get().countDown()
                                }
                            },
                        )
                    }
                }
            }

            val more = context.getString(R.string.more_actions)
            val openExternal = context.getString(R.string.download_open_external)
            val shareFile = context.getString(R.string.download_share_file)
            val openButton = context.getString(R.string.download_open)

            fun openMenuAndWait(action: String) {
                compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription(more).performClick()
                compose.waitUntil(8_000) { compose.onAllNodesWithText(action).fetchSemanticsNodes().isNotEmpty() }
            }

            fun assertViewIntent(intent: Intent) {
                assertEquals(Intent.ACTION_VIEW, intent.action)
                assertEquals("image/png", intent.type)
                assertEquals("content", intent.data?.scheme)
                assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            }

            fun assertTightenedBlocksAction(trigger: () -> Unit) {
                intents.clear()
                val enteredLatch = CountDownLatch(1)
                val resumeLatch = CountDownLatch(1)
                entered.set(enteredLatch)
                resume.set(resumeLatch)
                pause.set(true)
                trigger()
                compose.waitUntil(8_000) { enteredLatch.count == 0L }
                compose.runOnIdle { session.preferences.restoreGuest(allowedPrefs.copy(blocked = "private-tag")) }
                compose.waitForIdle()
                assertFalse(session.canReadOffline(item))
                val rejectedLatch = CountDownLatch(1)
                rejected.set(rejectedLatch)
                resumeLatch.countDown()
                compose.waitUntil(8_000) { rejectedLatch.count == 0L }
                compose.waitForIdle()
                assertTrue(intents.toString(), intents.isEmpty())
                assertNull(snackbar.currentSnackbarData)
            }

            compose.waitUntil(8_000) { compose.onAllNodesWithText(file.name).fetchSemanticsNodes().isNotEmpty() }
            openMenuAndWait(openExternal)
            compose.onNodeWithText(openExternal).performClick()
            compose.waitUntil(8_000) { intents.isNotEmpty() }
            assertViewIntent(requireNotNull(intents.poll()))
            assertTrue(intents.isEmpty())

            openMenuAndWait(shareFile)
            compose.onNodeWithText(shareFile).performClick()
            compose.waitUntil(8_000) { intents.isNotEmpty() }
            val chooser = requireNotNull(intents.poll())
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = requireNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("image/png", send.type)
            assertEquals("content", IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java)?.scheme)
            assertTrue((send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            assertTrue(intents.isEmpty())

            openMenuAndWait(openExternal)
            assertTightenedBlocksAction { compose.onNodeWithText(openExternal).performClick() }

            compose.runOnIdle { session.preferences.restoreGuest(allowedPrefs) }
            openMenuAndWait(shareFile)
            assertTightenedBlocksAction { compose.onNodeWithText(shareFile).performClick() }

            compose.runOnIdle {
                session.preferences.restoreGuest(allowedPrefs)
                showButton = true
            }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(openButton).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(openButton).performClick()
            compose.waitUntil(8_000) { intents.isNotEmpty() }
            assertViewIntent(requireNotNull(intents.poll()))
            assertTrue(intents.isEmpty())

            assertTightenedBlocksAction { compose.onNodeWithText(openButton).performClick() }
            compose.onNodeWithText(openButton).assertDoesNotExist()

            assertEquals(before, runBlocking { store.load() })
            assertArrayEquals(bytes, file.readBytes())
        } finally {
            pause.set(false)
            resume.get().countDown()
            scope.cancel()
            db.close()
            appContext.filesDir.deleteRecursively()
            context.deleteSharedPreferences(file.name)
            file.delete()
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
