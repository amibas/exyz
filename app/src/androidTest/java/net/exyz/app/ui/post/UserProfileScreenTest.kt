package net.exyz.app.ui.post

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.SitePreferences
import net.exyz.app.state.ProfileUploadsViewModel
import net.exyz.app.state.SiteSession
import net.exyz.app.state.UserProfileViewModel
import net.exyz.app.ui.about.TestPreferencesDataStore
import net.exyz.app.ui.gallery.rememberPostGridScrollStates
import net.exyz.app.ui.gallery.PostGridScrollStates
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import net.exyz.app.ui.navigation.PostDetailSource
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import net.exyz.app.R
import net.exyz.app.model.Comment
import net.exyz.app.model.Site
import net.exyz.app.model.UserProfile
import net.exyz.app.state.UserProfileState
import net.exyz.app.ui.navigation.ProfileTab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.After
import org.junit.Test
import java.util.Locale

class UserProfileScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun close() = scope.cancel()

    @Test
    fun profileWaitIsDelayedAndReloadKeepsTheSelectedTab() {
        var header by mutableStateOf(UserProfileState())
        val label = context.getString(R.string.user_profile_loading)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            UserProfileScreen(header, "Old", Site.E621, back = {}, retry = {}, login = {},
                tab = ProfileTab.FAVORITES, favorites = { Text("Favorites grid") })
        }
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithContentDescription(label).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithContentDescription(label).assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        compose.runOnIdle { header = UserProfileState(UserProfile(17, "Reader"), loading = false) }
        compose.mainClock.advanceTimeBy(300)
        val grid = compose.onNodeWithText("Favorites grid")
        val before = grid.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { header = header.copy(loading = true) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Reader").assertIsDisplayed()
        compose.onNodeWithText("Old").assertDoesNotExist()
        compose.onNodeWithContentDescription(label).assertIsDisplayed()
        assertEquals(before, grid.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun favoritesAppendRetainsRowsAndRetriesOnlyTheFailedPage() = appendRetry(ProfileTab.FAVORITES)

    @Test
    fun uploadsAppendRetainsRowsAndRetriesOnlyTheFailedPage() = appendRetry(ProfileTab.UPLOADS)

    private fun appendRetry(tab: ProfileTab) {
        val favorites = tab == ProfileTab.FAVORITES
        val release = java.util.concurrent.CountDownLatch(1)
        val retryRelease = java.util.concurrent.CountDownLatch(1)
        val reads = AtomicInteger()
        fun response(ids: IntRange): String {
            val rows = ids.joinToString { """{"id":$it,"rating":"s"}""" }
            return if (favorites) """{"ok":{"posts":[$rows],"raw_count":${ids.count()}}}"""
            else """{"ok":[$rows]}"""
        }
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                check((if (favorites) "public_favorites" else "search") in opJson)
                val attempt = reads.incrementAndGet()
                if (attempt == 1) {
                    check("\"page\":1" in opJson)
                    return response(1..40)
                }
                check("\"page\":2" in opJson)
                if (attempt <= 3) {
                    val gate = if (attempt == 2) release else retryRelease
                    check(gate.await(15, java.util.concurrent.TimeUnit.SECONDS))
                    return """{"err":{"code":"network"}}"""
                }
                return response(41..41)
            }
            override fun cancel(requestId: Long) = Unit
        }) { it.run() }
        val settings = SettingsRepository(TestPreferencesDataStore(), scope)
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        session.preferences.restoreGuest(SitePreferences())
        val vm = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = favorites)
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(input) { input.requestInputMode(InputMode.Keyboard) }
            MaterialTheme { RealProfileGrid(vm, tab, 41L) {} }
        }
        val retry = context.getString(R.string.retry)
        val reason = context.getString(R.string.append_network)
        fun awaitFailure() {
            compose.waitUntil(5000) { compose.onAllNodes(hasText(reason)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(reason).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.network_error)).assertDoesNotExist()
        }
        try {
            compose.waitUntil(5000) { compose.onAllNodes(hasText("#1")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(39)
            compose.waitUntil(5000) { reads.get() == 2 }
            val last = compose.onNodeWithText("#40").assertIsDisplayed()
            val before = last.fetchSemanticsNode().boundsInRoot
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithText(context.getString(R.string.append_loading)).assertIsDisplayed()
            release.countDown()
            awaitFailure()
            assertEquals(before, last.fetchSemanticsNode().boundsInRoot)
            val action = compose.onNodeWithText(retry)
            action.performSemanticsAction(SemanticsActions.RequestFocus)
            action.performKeyInput { pressKey(Key.Enter) }
            compose.waitUntil(5000) { reads.get() == 3 }
            compose.onNodeWithContentDescription(retry).assertIsFocused().assertIsNotEnabled()
                .performKeyInput { pressKey(Key.Enter) }
            retryRelease.countDown()
            awaitFailure()
            action.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        } finally {
            release.countDown()
            retryRelease.countDown()
        }
        compose.waitUntil(5000) { vm.state.value.page == 2 }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(40)
        compose.onNodeWithText("#41").assertIsDisplayed()
        compose.onNodeWithText(retry).assertDoesNotExist()
        assertEquals(4, reads.get())
    }

    @Test
    fun realProfileGridsNavigateBothTabsAndReturnWithoutWrites() {
        val writes = AtomicInteger()
        fun rows(base: Int) = (1..20).joinToString { """{"id":${base + it},"rating":"s"}""" }
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String = when {
                opJson.contains("user_profile") -> """{"ok":{"id":17,"name":"Reader","favorite_count":1}}"""
                opJson.contains("public_favorites") -> """{"ok":{"posts":[${rows(200)}],"raw_count":20}}"""
                opJson.contains("search") -> """{"ok":[${rows(100)}]}"""
                else -> { writes.incrementAndGet(); """{"err":{"code":"unsupported"}}""" }
            }
            override fun cancel(requestId: Long) = Unit
        }) { it.run() }
        val settings = SettingsRepository(TestPreferencesDataStore(), scope)
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        session.preferences.restoreGuest(SitePreferences())
        val profile = UserProfileViewModel(session, 17, scope)
        val uploads = ProfileUploadsViewModel(session, 17, settings, scope)
        val favorites = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        val stack = mutableStateListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        var tab by mutableStateOf(ProfileTab.UPLOADS)
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            MaterialTheme {
                when (val route = navigator.current) {
                    is AppRoute.UserProfile -> holder.SaveableStateProvider(route.entryId) {
                        val header by profile.state.collectAsState()
                        val uploadScroll = rememberPostGridScrollStates()
                        val favoriteScroll = rememberPostGridScrollStates()
                        UserProfileScreen(header, route.displayName, Site.E621, back = { navigator.pop() }, retry = profile::reload,
                            login = navigator::openLogin, tab = tab, selectTab = { tab = it },
                            uploads = { RealProfileGrid(uploads, ProfileTab.UPLOADS, null, uploadScroll) { navigator.openPost(it, PostDetailSource.PROFILE, ProfileTab.UPLOADS) } },
                            favorites = { RealProfileGrid(favorites, ProfileTab.FAVORITES, header.profile?.favoriteCount, favoriteScroll) { navigator.openPost(it, PostDetailSource.PROFILE, ProfileTab.FAVORITES) } })
                    }
                    is AppRoute.PostDetail -> Column {
                        Text("Detail ${route.postId}")
                        Button(onClick = { navigator.pop() }) { Text("Return") }
                    }
                    else -> Column {
                        ProfileLink(R.string.user_profile_uploader, 17, "Reader", navigator::openUserProfile)
                        ProfileLink(R.string.user_profile_creator, 17, "Creator", navigator::openUserProfile)
                        CommentItem(Comment(1, "Author", 17, body = "Hello", createdAt = "", score = 0, hidden = false),
                            Site.E621, navigator::openUserProfile, quoteEnabled = false, quote = null)
                    }
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.user_profile_uploader, "Reader")).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("#101")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(10)
        compose.onNodeWithText("#111").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Detail 111").assertIsDisplayed()
        compose.onNodeWithText("Return").performClick()
        compose.onNodeWithText(context.getString(R.string.user_profile_public_favorites)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("#201")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(7)
        compose.onNodeWithText("#208").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Detail 208").assertIsDisplayed()
        compose.onNodeWithText("Return").performClick()
        compose.onNodeWithText("#208").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_uploads)).performClick()
        compose.onNodeWithText("#111").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        compose.onNodeWithText(context.getString(R.string.user_profile_uploader, "Reader")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_creator, "Creator")).performClick()
        compose.onNodeWithText("Reader").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        compose.onNodeWithText("Author").performClick()
        compose.onNodeWithText("Reader").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.user_profile_open, "Author")).performClick()
        compose.onNodeWithText("Reader").assertIsDisplayed()
        assertEquals(0, writes.get())
    }

    @Composable
    private fun RealProfileGrid(vm: ProfileUploadsViewModel, tab: ProfileTab, count: Long?,
        scroll: PostGridScrollStates = rememberPostGridScrollStates(), open: (Long) -> Unit) {
        val state by vm.state.collectAsState()
        val display = remember { GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST) }
        ProfileGrid(vm, state, state.posts, scroll, display, tab, count, false, emptySet(), emptySet(), false,
            login = {}, open = { open(it.id) }, bookmark = {}, chooseBookmarkFolder = {}, favorite = {})
    }

    @Test
    fun expiredProfileGridReturnsToSameTabAfterVerifiedSignInWithoutReplay() {
        val reads = AtomicInteger()
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String = when {
                "verify" in opJson || "settings" in opJson -> """{"ok":{"id":7,"name":"Reader"}}"""
                "user_profile" in opJson -> """{"ok":{"id":17,"name":"Owner","favorite_count":1}}"""
                "public_favorites" in opJson -> {
                    reads.incrementAndGet()
                    if (apiKey == "old") """{"err":{"code":"auth","http_status":401}}"""
                    else """{"ok":{"posts":[{"id":202,"rating":"s"}],"raw_count":1}}"""
                }
                else -> error("Unexpected operation")
            }
            override fun cancel(requestId: Long) = Unit
        }) { it.run() }
        val settings = SettingsRepository(TestPreferencesDataStore(), scope)
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        runBlocking { session.signIn("Reader", "old") {} }
        val profile = UserProfileViewModel(session, 17, scope)
        val favorites = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        val navigator = AppNavigator(mutableStateListOf(AppRoute.Browse, AppRoute.UserProfile(17)))
        compose.setContent {
            MaterialTheme {
                if (navigator.current == AppRoute.Login) Text("Login required")
                else {
                    val header by profile.state.collectAsState()
                    UserProfileScreen(header, null, Site.E621, back = { navigator.pop() }, retry = profile::reload,
                        login = navigator::openLogin, tab = ProfileTab.FAVORITES, favorites = {
                            val state by favorites.state.collectAsState()
                            ProfileGrid(favorites, state, state.posts, rememberPostGridScrollStates(),
                                GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST), ProfileTab.FAVORITES,
                                header.profile?.favoriteCount, false, emptySet(), emptySet(), false,
                                login = navigator::openLogin, open = {}, bookmark = {}, chooseBookmarkFolder = {}, favorite = {})
                        })
                }
            }
        }
        val signIn = context.getString(R.string.sign_in)
        compose.waitUntil(5000) { compose.onAllNodes(hasText(signIn)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(signIn).performClick()
        compose.onNodeWithText("Login required").assertIsDisplayed()
        val generation = session.accountGeneration
        runBlocking { session.signIn("Reader", "renewed") {} }
        compose.runOnIdle { navigator.onAccountChanged(true, session.accountGeneration != generation) }
        compose.waitUntil(5000) { compose.onAllNodes(hasText("#202")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.user_profile_public_favorites)).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
        )
        compose.onNodeWithText("Owner").assertIsDisplayed()
        assertEquals(2, reads.get())
    }

    @Test
    fun favoritesRetryAndEmptyListingRequireAnExplicitZero() {
        val reads = AtomicInteger()
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                check("public_favorites" in opJson)
                return if (reads.incrementAndGet() == 1) """{"err":{"code":"network"}}"""
                    else """{"ok":{"posts":[],"raw_count":0}}"""
            }
            override fun cancel(requestId: Long) = Unit
        }) { it.run() }
        val settings = SettingsRepository(TestPreferencesDataStore(), scope)
        val session = SiteSession(Site.E621, scope, GalleryGateway(Site.E621, native), PreferencesGateway(Site.E621, settings, native))
        session.preferences.restoreGuest(SitePreferences())
        val favorites = ProfileUploadsViewModel(session, 17, settings, scope, publicFavorites = true)
        var count by mutableStateOf<Long?>(null)
        compose.setContent { MaterialTheme { RealProfileGrid(favorites, ProfileTab.FAVORITES, count) {} } }
        compose.waitUntil(5000) { compose.onAllNodes(hasText(context.getString(R.string.retry))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.network_error)).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        val unavailable = context.getString(R.string.user_profile_favorites_unavailable)
        compose.waitUntil(5000) { compose.onAllNodes(hasText(unavailable)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        compose.runOnIdle { count = 5L }
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        compose.runOnIdle { count = 0L }
        compose.onNodeWithText(context.getString(R.string.user_profile_favorites_empty)).assertIsDisplayed()
        assertEquals(2, reads.get())
    }

    @Test
    fun profileTabsSwitchContentAndExposeSelectedState() {
        var tab by mutableStateOf(ProfileTab.UPLOADS)
        compose.setContent {
            MaterialTheme {
                UserProfileScreen(
                    UserProfileState(profile = UserProfile(id = 17, name = "Reader"), loading = false),
                    null, Site.E621, back = {}, retry = {}, login = {},
                    tab = tab, selectTab = { tab = it },
                    uploads = { Text("Upload grid") }, favorites = { Text("Favorites grid") },
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.user_profile_public_favorites)).performClick()
        compose.onNodeWithText("Favorites grid").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_public_favorites)).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
        )
        compose.onNodeWithText(context.getString(R.string.user_profile_uploads)).performClick()
        compose.onNodeWithText("Upload grid").assertIsDisplayed()
    }

    @Test
    fun uploaderAndCommentTargetsUseIdsAndLeaveUnknownAccountsPassive() {
        val opened = mutableListOf<Long>()
        val open: (Long, String) -> Unit = { id, _ -> opened += id }
        compose.setContent {
            MaterialTheme {
                Column {
                    ProfileLink(R.string.user_profile_uploader, 7, "Artist", open)
                    ProfileLink(R.string.user_profile_uploader, 0, "Unknown", open)
                    ProfileLink(R.string.user_profile_creator, 8, "Unsupported", null)
                    CommentItem(Comment(1, "Reader", 9, body = "Text", createdAt = "", score = 0, hidden = false), Site.BLEP, open, quoteEnabled = false, quote = null)
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.user_profile_uploader, "Artist")).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(context.getString(R.string.user_profile_uploader, "Unknown")).assertHasNoClickAction()
        compose.onNodeWithText(context.getString(R.string.user_profile_creator, "Unsupported")).assertHasNoClickAction()
        compose.onNodeWithText("Reader").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.user_profile_open, "Reader")).assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(listOf(7L, 9L, 9L), opened) }
    }

    @Test
    fun profileActionsAndAnnouncementsUseBothLocales() {
        for ((locale, expected) in listOf(Locale.ENGLISH to "Open Reader’s profile", Locale.CHINESE to "查看Reader的用户资料")) {
            val configuration = android.content.res.Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(configuration)
            assertEquals(expected, localized.getString(R.string.user_profile_open, "Reader"))
        }
        compose.setContent {
            MaterialTheme {
                UserProfileScreen(
                    UserProfileState(loading = false, error = R.string.user_profile_unavailable), null, Site.E621,
                    back = {}, retry = {}, login = {},
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.user_profile_unavailable))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun uploadsReturnToScrolledPositionAfterOpeningPost() {
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            var detail by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            MaterialTheme {
                if (detail) Button(onClick = { detail = false }) { Text("Return") }
                else holder.SaveableStateProvider("profile") {
                    UserProfileScreen(
                        UserProfileState(UserProfile(7, "Reader"), loading = false), null, Site.E621,
                        back = {}, retry = {}, login = {}, uploads = {
                            val scroll = rememberLazyListState()
                            LazyColumn(state = scroll, modifier = Modifier.testTag("uploads")) {
                                items((1..100).toList()) { id ->
                                    Button(onClick = { detail = true }) { Text("Post $id") }
                                }
                            }
                        },
                    )
                }
            }
        }
        compose.onNodeWithTag("uploads").performScrollToNode(hasText("Post 50"))
        compose.onNodeWithText("Post 50").performClick()
        compose.onNodeWithText("Return").performClick()
        compose.onNodeWithText("Post 50").assertIsDisplayed()
    }

    @Test
    fun retryReplacesUnavailableStateWithCanonicalNameAndKnownCounts() {
        val state = mutableStateOf(UserProfileState(loading = false, error = R.string.limited, retryBlocked = true))
        var backed = false
        compose.setContent {
            MaterialTheme {
                UserProfileScreen(state.value, "Old", Site.FLOOFGENS, back = { backed = true }, retry = {
                    state.value = UserProfileState(UserProfile(7, "Current", isBanned = true, commentCount = 0), loading = false)
                }, login = {})
            }
        }
        compose.onNodeWithText(context.getString(R.string.retry)).assertIsNotEnabled()
        compose.runOnIdle { state.value = UserProfileState(loading = false, error = R.string.user_profile_unavailable) }
        compose.onNodeWithText(context.getString(R.string.user_profile_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.retry)).performClick()
        compose.onNodeWithText("Current").assertIsDisplayed()
        compose.onNodeWithText("Old").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.user_profile_banned)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_comment_count, 0)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.user_profile_upload_count, 0)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        compose.runOnIdle { assertEquals(true, backed) }
    }
}
