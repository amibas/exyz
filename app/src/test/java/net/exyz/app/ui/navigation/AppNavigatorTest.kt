package net.exyz.app.ui.navigation

import kotlinx.serialization.json.Json
import net.exyz.app.model.GalleryPage
import net.exyz.app.state.RankingPeriod
import net.exyz.app.state.SortMode
import net.exyz.app.ui.account.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigatorTest {
    @Test
    fun profileOriginSurvivesTraversalAndReturnsToTheSameEntry() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        navigator.openUserProfile(17, "Reader")
        val profile = navigator.current as AppRoute.UserProfile
        navigator.openPost(101, PostDetailSource.PROFILE)
        assertEquals(AppRoute.PostDetail(101, PostDetailSource.PROFILE, profile.entryId), navigator.current)
        val restored = json.decodeFromString(AppRoute.serializer(), json.encodeToString(AppRoute.serializer(), navigator.current))
        assertEquals(navigator.current, restored)
        navigator.replaceTopPost(102)
        navigator.openLogin()
        navigator.onAccountChanged(signedIn = true, switched = false)
        assertEquals(17L, navigator.uploadOwner(navigator.current as AppRoute.PostDetail))
        navigator.openRelatedPost(103)
        assertEquals(AppRoute.PostDetail(103, PostDetailSource.PROFILE, profile.entryId), navigator.current)
        assertNull(navigator.uploadOwner(navigator.current as AppRoute.PostDetail))
        navigator.pop()
        navigator.pop()
        assertEquals(profile, navigator.current)
    }

    @Test
    fun profileFavoritesOriginSurvivesSerializationAndTraversal() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        navigator.openUserProfile(17, "Reader")
        val profile = navigator.current as AppRoute.UserProfile
        navigator.openPost(101, PostDetailSource.PROFILE, ProfileTab.FAVORITES)
        val expected = AppRoute.PostDetail(101, PostDetailSource.PROFILE, profile.entryId, ProfileTab.FAVORITES)
        assertEquals(expected, navigator.current)
        assertEquals(expected, json.decodeFromString(AppRoute.serializer(), json.encodeToString(AppRoute.serializer(), expected)))
        assertNull(navigator.uploadOwner(expected))
        navigator.replaceTopPost(102)
        navigator.openRelatedPost(103)
        assertEquals(expected.copy(postId = 103), navigator.current)
    }

    private val json = Json { encodeDefaults = true }

    @Test
    fun topLevelNavigationResetsToBrowseOrBrowseTarget() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)

        navigator.openDestination(Destination.Pools)
        assertEquals(listOf(AppRoute.Browse, AppRoute.Pools), stack)
        assertEquals(Destination.Pools, navigator.activeDestination())

        navigator.openDestination(Destination.Subscriptions)
        assertEquals(listOf(AppRoute.Browse, AppRoute.Subscriptions), stack)
        assertEquals(Destination.Subscriptions, navigator.activeDestination())

        navigator.openDestination(Destination.Browse)
        assertEquals(listOf(AppRoute.Browse), stack)
        assertEquals(Destination.Browse, navigator.activeDestination())
    }

    @Test
    fun blankSearchReselectionRetainsDraftEntryButSubmittedSearchResets() {
        val navigator = AppNavigator(mutableListOf(AppRoute.Browse))
        navigator.openDestination(Destination.Search)
        val blank = navigator.current
        navigator.openDestination(Destination.Search)
        assertEquals(blank, navigator.current)

        navigator.openSearch("", mapOf("type" to "png"))
        navigator.openDestination(Destination.Search)
        assertEquals(emptyMap<String, String>(), (navigator.current as AppRoute.Search).filters)
        assertTrue(navigator.pop())
        assertEquals(AppRoute.Browse, navigator.current)
    }

    @Test
    fun refiningNormalizedTermsUpdatesOneEntryAndKeepsFiltersWhenBranching() {
        val navigator = AppNavigator(mutableListOf(AppRoute.Browse))
        navigator.openDestination(Destination.Search)
        navigator.openSearch("fox blue", mapOf("type" to "png"))
        val first = navigator.current as AppRoute.Search
        navigator.openSearch(" fox   blue ", mapOf("type" to "jpg"))
        val refined = first.copy(filters = mapOf("type" to "jpg"))
        assertEquals(refined, navigator.current)
        navigator.openSearch("bear")
        assertEquals(refined.filters, (navigator.current as AppRoute.Search).filters)
        navigator.pop()
        assertEquals(refined, navigator.current)
        navigator.pop()
        assertEquals(AppRoute.Browse, navigator.current)
    }

    @Test
    fun tagSearchAndRelatedPostDrillDownAndPopCleanly() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)

        navigator.openDestination(Destination.Search)
        assertEquals("", (navigator.current as AppRoute.Search).query)
        assertEquals(2, stack.size)

        // First non-empty search replaces empty Search("") root so Back returns to Browse.
        navigator.openSearch("  fox   blue  ")
        val first = navigator.current as AppRoute.Search
        assertEquals("fox blue", first.query)
        assertEquals(listOf(AppRoute.Browse, first), stack)

        // Chaining a second search pushes instead of replacing.
        navigator.openSearch("wolf")
        val second = navigator.current as AppRoute.Search
        assertEquals("wolf", second.query)
        assertEquals(listOf(AppRoute.Browse, first, second), stack)

        // Opening the same search query again is a no-op.
        navigator.openSearch("wolf")
        assertEquals(3, stack.size)

        // Drill into PostDetail and chain a related Post.
        navigator.openPost(101L)
        assertEquals(AppRoute.PostDetail(101L, PostDetailSource.SEARCH), navigator.current)
        navigator.openRelatedPost(202L)
        navigator.openRelatedPost(303L)
        assertEquals(
            listOf(
                AppRoute.Browse,
                first,
                second,
                AppRoute.PostDetail(101L, PostDetailSource.SEARCH),
                AppRoute.PostDetail(202L, PostDetailSource.SEARCH),
                AppRoute.PostDetail(303L, PostDetailSource.SEARCH),
            ),
            stack,
        )

        // Selecting an already-visited related post in the trailing chain unwinds back to it.
        navigator.openRelatedPost(202L)
        assertEquals(AppRoute.PostDetail(202L, PostDetailSource.SEARCH), navigator.current)
        assertEquals(5, stack.size)

        // Neighbor traversal replaces only the top PostDetail.
        navigator.replaceTopPost(203L)
        assertEquals(AppRoute.PostDetail(203L, PostDetailSource.SEARCH), navigator.current)
        assertEquals(5, stack.size)

        assertTrue(navigator.pop())
        assertEquals(AppRoute.PostDetail(101L, PostDetailSource.SEARCH), navigator.current)
        assertTrue(navigator.pop())
        assertEquals(second, navigator.current)
        assertTrue(navigator.pop())
        assertEquals(first, navigator.current)
        assertTrue(navigator.pop())
        assertEquals(AppRoute.Browse, navigator.current)
        assertFalse(navigator.pop())
    }

    @Test
    fun accountSwitchKeepsTheLatestSearchEvenWhenOpenedFromAnOlderDetail() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        navigator.openSearch("old")
        navigator.openPost(11)
        navigator.openSearch("latest")
        val latest = navigator.current
        navigator.openPost(12)
        navigator.openLogin()
        navigator.onAccountChanged(signedIn = true, switched = true)
        assertEquals(listOf(AppRoute.Browse, latest), stack)
        assertEquals("latest", navigator.activeSearchQuery())
    }

    @Test
    fun reauthenticationReturnsToDiscussionButSwitchUnderLoginDropsCommunityHistory() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        navigator.openDestination(Destination.Favorites)
        navigator.openUserProfile(7, "Author")
        navigator.openPost(9)
        val discussion = stack.toList()
        navigator.openLogin()
        navigator.onAccountChanged(signedIn = true, switched = false)
        assertEquals(discussion, stack)
        navigator.openLogin()
        navigator.onAccountChanged(signedIn = true, switched = true)
        assertEquals(listOf(AppRoute.Browse, AppRoute.Favorites), stack)
    }

    @Test
    fun readingOverlaysKeepUnderlyingDestinationAndSearchEntryActive() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        assertEquals(Destination.Browse, navigator.activeReadingDestination())

        navigator.openPost(10)
        assertEquals(Destination.Browse, navigator.activeReadingDestination())
        navigator.openPoolDetail(20)
        assertEquals(Destination.Browse, navigator.activeReadingDestination())
        navigator.openPoolReader(20, 10)
        assertEquals(Destination.Browse, navigator.activeReadingDestination())

        navigator.openSearch("first")
        val first = navigator.current as AppRoute.Search
        assertEquals(Destination.Search, navigator.activeReadingDestination())
        assertTrue(navigator.isSearchEntryActive(first.entryId))

        navigator.openPost(11)
        assertTrue(navigator.isSearchEntryActive(first.entryId))

        navigator.openSearch("second")
        val second = navigator.current as AppRoute.Search
        assertFalse(navigator.isSearchEntryActive(first.entryId))
        assertTrue(navigator.isSearchEntryActive(second.entryId))

        navigator.openAbout()
        assertNull(navigator.activeReadingDestination())
        assertFalse(navigator.isSearchEntryActive(second.entryId))
        navigator.pop()
        assertTrue(navigator.isSearchEntryActive(second.entryId))
    }


    @Test
    fun profileRoutesUseIdsAndClearOnAccountChanges() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        navigator.openPost(5)
        navigator.openUserProfile(0, "unknown")
        assertEquals(AppRoute.PostDetail(5), navigator.current)
        navigator.openUserProfile(8, "old name")
        assertEquals(8L, (navigator.current as AppRoute.UserProfile).userId)
        assertEquals("old name", (navigator.current as AppRoute.UserProfile).displayName)
        assertTrue(navigator.pop())
        assertEquals(AppRoute.PostDetail(5), navigator.current)
        navigator.openUserProfile(8, "old name")
        navigator.openLogin()
        navigator.onAccountChanged(signedIn = true, switched = true)
        assertEquals(listOf(AppRoute.Browse), stack)
    }

    @Test
    fun nestedVisitsHaveIndependentEntriesAndRestoreWithoutProfileMetadata() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        navigator.openUserProfile(5, "Name")
        val first = navigator.current
        navigator.openPost(8)
        navigator.openUserProfile(5, "Name")
        assertFalse(first == navigator.current)
        val saved = json.encodeToString(AppRoute.serializer(), navigator.current)
        val restored = json.decodeFromString(AppRoute.serializer(), saved) as AppRoute.UserProfile
        assertEquals(5L, restored.userId)
        assertNull(restored.displayName)
        assertFalse(restored.isTopLevel)
        navigator.pop()
        navigator.pop()
        assertEquals(first, navigator.current)
        navigator.resetForSite()
        assertEquals(listOf(AppRoute.Browse), stack)
    }

    @Test
    fun logoutFromProfileLoginRemovesInaccessibleFavorites() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)
        navigator.openDestination(Destination.Favorites)
        navigator.openPost(1)
        navigator.openUserProfile(8, "old name")
        navigator.openLogin()
        navigator.onAccountChanged(signedIn = false, switched = true)
        assertEquals(listOf(AppRoute.Browse, AppRoute.Login), stack)
        assertTrue(navigator.pop())
        assertEquals(AppRoute.Browse, navigator.current)
    }

    @Test
    fun poolAndSettingsSubFlowsPreserveBackOrder() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)

        navigator.openDestination(Destination.Pools)
        navigator.openPoolDetail(48L, fromBookmark = false)
        navigator.openPoolReader(48L, startPostId = 9001L)
        assertEquals(
            listOf(
                AppRoute.Browse,
                AppRoute.Pools,
                AppRoute.PoolDetail(48L, fromBookmark = false),
                AppRoute.PoolReader(48L, startPostId = 9001L),
            ),
            stack,
        )
        assertEquals(Destination.Pools, navigator.activeDestination())
        assertTrue(navigator.pop())
        assertEquals(AppRoute.PoolDetail(48L, fromBookmark = false), navigator.current)
        assertTrue(navigator.pop())
        assertEquals(AppRoute.Pools, navigator.current)

        navigator.openDestination(Destination.Account)
        navigator.openSettings(SettingsSection.Gallery)
        navigator.openGalleryDisplaySettings(GalleryPage.SEARCH)
        assertEquals(Destination.Account, navigator.activeDestination())
        assertTrue(navigator.pop())
        assertEquals(AppRoute.Settings(SettingsSection.Gallery), navigator.current)
        navigator.openAbout()
        assertEquals(AppRoute.About, navigator.current)
        assertTrue(navigator.pop())
        assertEquals(AppRoute.Settings(SettingsSection.Gallery), navigator.current)
    }

    @Test
    fun downloadedPoolReaderKeepsItsOfflineSourceAfterRestoration() {
        val navigator = AppNavigator(mutableListOf<AppRoute>(AppRoute.Browse, AppRoute.Downloads))
        navigator.openPoolReader(43, startPostId = 12, offlineOnly = true)
        val encoded = json.encodeToString(AppRoute.serializer(), navigator.current)
        assertEquals(AppRoute.PoolReader(43, 12, offlineOnly = true), json.decodeFromString(AppRoute.serializer(), encoded))
    }

    @Test
    fun visibleDetailPostIdMatchesOnlyActivePostDetailRoute() {
        assertEquals(42L, AppRoute.PostDetail(42L, PostDetailSource.BROWSE).visiblePostId())
        assertNull(AppRoute.Browse.visiblePostId())
        assertNull(AppRoute.PoolReader(99L, 4L).visiblePostId())
        assertNull(AppRoute.PoolDetail(99L).visiblePostId())
        assertNull(AppRoute.Downloads.visiblePostId())
        assertNull(AppRoute.About.visiblePostId())
    }

    @Test
    fun expiredAccountLoginCanBeCancelledOrCompletedWithoutReplayingAction() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse, AppRoute.PostDetail(10L))
        val navigator = AppNavigator(stack)
        navigator.openLogin()
        assertEquals(AppRoute.Login, navigator.current)
        navigator.pop()
        assertEquals(AppRoute.PostDetail(10L), navigator.current)
        navigator.openLogin()
        navigator.onSignedIn()
        assertEquals(AppRoute.PostDetail(10L), navigator.current)
    }

    @Test
    fun accountSignInSignOutAndSwitchFallbackSafely() {
        val stack = mutableListOf<AppRoute>(AppRoute.Browse)
        val navigator = AppNavigator(stack)

        // Sign-in returns from pushed Login to the previous route.
        navigator.openDestination(Destination.Bookmarks)
        navigator.openPost(10L)
        navigator.openLogin()
        navigator.onSignedIn()
        assertEquals(
            listOf(AppRoute.Browse, AppRoute.Bookmarks, AppRoute.PostDetail(10L, PostDetailSource.BOOKMARKS)),
            stack,
        )

        // Signing out from Favorites pops back to Browse.
        navigator.openDestination(Destination.Favorites)
        navigator.openPost(77L)
        navigator.onAccountChanged(signedIn = false, switched = true)
        assertEquals(listOf(AppRoute.Browse), stack)

        // Signing out from Account Settings keeps the user on Account Settings to see Sign In.
        navigator.openDestination(Destination.Account)
        navigator.openSettings(SettingsSection.Account)
        navigator.onAccountChanged(signedIn = false, switched = true)
        assertEquals(listOf(AppRoute.Browse, AppRoute.Account, AppRoute.Settings(SettingsSection.Account)), stack)

        // Switching accounts pops stale Post/Pool details back to the owning root.
        navigator.openDestination(Destination.Pools)
        navigator.openPoolDetail(48L, fromBookmark = true)
        navigator.openPoolReader(48L, 123L)
        navigator.onAccountChanged(signedIn = true, switched = true)
        assertEquals(listOf(AppRoute.Browse, AppRoute.Pools), stack)

        // Site switch resets unconditionally to [Browse].
        navigator.resetForSite()
        assertEquals(listOf(AppRoute.Browse), stack)
    }

    @Test
    fun appRouteSerializationRoundTripsEveryRouteVariant() {
        val routes: List<AppRoute> = listOf(
            AppRoute.Browse,
            AppRoute.Search("fox blue", mapOf("type" to "png"), sort = SortMode.TOP_SCORE, rankingPeriod = RankingPeriod.WEEK),
            AppRoute.Popular,
            AppRoute.Pools,
            AppRoute.Subscriptions,
            AppRoute.Bookmarks,
            AppRoute.History,
            AppRoute.Favorites,
            AppRoute.Downloads,
            AppRoute.Account,
            AppRoute.Login,
            AppRoute.PostDetail(42L, PostDetailSource.HISTORY),
            AppRoute.PoolDetail(48L, fromBookmark = true),
            AppRoute.PoolReader(48L, startPostId = 99L),
            AppRoute.Settings(SettingsSection.Gallery),
            AppRoute.GalleryDisplaySettings(GalleryPage.SUBSCRIPTIONS),
            AppRoute.About,
        )

        for (route in routes) {
            val encoded = json.encodeToString(AppRoute.serializer(), route)
            val decoded = json.decodeFromString(AppRoute.serializer(), encoded)
            assertEquals(route, decoded)
        }
    }
}
