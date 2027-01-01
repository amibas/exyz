package net.exyz.app.state

import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.data.WirePostDto
import net.exyz.app.data.toDomain
import net.exyz.app.model.SitePreferences
import net.exyz.app.model.Site
import net.exyz.app.model.VoteDirection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class PostVoteTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val calls = Channel<Call>(Channel.UNLIMITED)
    private val transport = object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            if (op.getValue("op").jsonPrimitive.content == "settings") return """{"ok":{"id":1,"name":"member"}}"""
            val call = Call(op, username)
            calls.trySend(call).getOrThrow()
            return call.result.get(20, TimeUnit.SECONDS)
        }

        override fun cancel(requestId: Long) = Unit
    }
    private val native = NativeClient(transport) { it.run() }
    private val site = Site.BLEP
    private val session = SiteSession(
        site, scope, GalleryGateway(site, native),
        PreferencesGateway(site, SettingsRepository(InMemoryPreferencesDataStore(emptyPreferences()), scope), native),
    )
    private val saved = WirePostDto(12, description = "saved", score = 9).toDomain(site)

    private class Call(val op: JsonObject, val viewer: String) {
        val result = CompletableFuture<String>()
        fun detail(vote: Int?, score: Int) {
            result.complete("""{"ok":{"id":12,"vote":$vote,"score":$score}}""")
        }
    }

    private suspend fun next(op: String = "post", viewer: String = "member") = withTimeout(10_000) {
        calls.receive().also {
            assertEquals(op, it.op.getValue("op").jsonPrimitive.content)
            assertEquals(12L, it.op.getValue("id").jsonPrimitive.long)
            assertEquals(viewer, it.viewer)
        }
    }

    private suspend fun PostDetailViewModel.await(predicate: (PostDetailUiState) -> Boolean) =
        withTimeout(10_000) { state.first(predicate) }

    @After fun tearDown() { scope.cancel() }

    @Test fun twentyTapsAcrossEntriesProduceOneSwitchThenSelectedTapWithdrawsAndReadsBack() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        val first = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().detail(-1, 9)
        first.await { it.vote.direction == VoteDirection.Down }
        val second = PostDetailViewModel(session, 12, coroutineScope = scope)
        val read = next()
        second.await { it.vote.checking }
        read.detail(-1, 9)
        second.await { it.vote.direction == VoteDirection.Down }
        repeat(20) { (if (it % 2 == 0) first else second).vote(VoteDirection.Up) }
        val write = next("post_vote")
        assertEquals(1L, write.op.getValue("direction").jsonPrimitive.long)
        val pending = second.await { it.vote.pending }
        assertEquals(11, pending.vote.score)
        assertEquals(VoteDirection.Up, pending.vote.direction)
        assertEquals(9, pending.post?.score)
        write.result.complete("""{"ok":{"direction":1,"score":18}}""")
        first.await { it.post?.score == 18 && !it.vote.pending }
        // Each entry publishes independently. Wait for this one to leave the first pending vote.
        val selected = second.await { it.post?.score == 18 && !it.vote.pending }
        assertEquals(VoteDirection.Up, selected.vote.direction)
        assertTrue(selected.vote.enabled)
        assertEquals(18, session.postCache.get(12)?.score)
        second.vote(VoteDirection.Up)
        val undo = next("post_vote")
        assertEquals(0L, undo.op.getValue("direction").jsonPrimitive.long)
        val withdrawing = second.await { it.vote.pending }
        assertEquals(17, withdrawing.vote.score)
        assertEquals(VoteDirection.None, withdrawing.vote.direction)
        undo.result.complete("""{"ok":{}}""")
        next().detail(0, 20)
        for (entry in listOf(first, second)) {
            val settled = entry.await { it.post?.score == 20 }
            assertEquals(VoteDirection.None, settled.vote.direction)
            assertTrue(settled.vote.enabled)
        }
        assertFalse(calls.tryReceive().isSuccess)
    }

    private suspend fun openSignedIn(): PostDetailViewModel {
        session.switchAccount(Credentials("member", "key"))
        val vm = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().detail(1, 10)
        vm.await { it.vote.direction == VoteDirection.Up }
        return vm
    }

    @Test fun blepZeroAndTimeoutRequireAuthenticatedReadBeforeAnyFurtherWrite() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"ok":{"direction":0,"score":8}}""")
        val check = next()
        vm.vote(VoteDirection.Down)
        check.detail(-1, 14)
        vm.await { it.vote.direction == VoteDirection.Down && it.post?.score == 14 }
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"err":{"code":"network"}}""")
        next().result.complete("""{"err":{"code":"network"}}""")
        val unresolved = vm.await { it.vote.problem != null && !it.vote.checking }
        assertEquals(14, unresolved.post?.score)
        assertEquals(VoteDirection.Unknown, unresolved.vote.direction)
        vm.vote(VoteDirection.Up)
        vm.retryVote()
        next().detail(0, 19)
        vm.await { it.vote.direction == VoteDirection.None }
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun denialRestoresSelectionAndScoreAndLockedVoteReconciles() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"err":{"code":"denied","http_status":403}}""")
        val rollback = vm.await { it.vote.problem != null }
        assertEquals(10, rollback.vote.score)
        assertEquals(VoteDirection.Up, rollback.vote.direction)
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"err":{"code":"bad_request","http_status":422}}""")
        next().detail(0, 10)
        val locked = vm.await { it.vote.direction == VoteDirection.None && it.vote.problem != null }
        assertEquals(10, locked.vote.score)
    }

    @Test fun verifiedRequestedVoteClearsUncertaintyAndFailedUndoExplainsRollback() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"err":{"code":"network"}}""")
        next().detail(-1, 8)
        assertEquals(null, vm.await { it.vote.direction == VoteDirection.Down && it.vote.enabled }.vote.problem)
        vm.vote(VoteDirection.Down)
        val undo = next("post_vote")
        assertEquals(0L, undo.op.getValue("direction").jsonPrimitive.long)
        undo.result.complete("""{"ok":{}}""")
        next().detail(-1, 8)
        val rolledBack = vm.await { it.vote.direction == VoteDirection.Down && it.vote.enabled }
        assertEquals(net.exyz.app.R.string.vote_rejected, rolledBack.vote.problem?.message)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun expiredCredentialsAndCooldownAreActionableAndNeverReplay() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"err":{"code":"auth","http_status":401}}""")
        vm.await { it.vote.problem?.signIn == true }
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"err":{"code":"limited","http_status":429,"retry_after_ms":120000}}""")
        val limited = vm.await { it.vote.waiting }
        assertFalse(limited.vote.enabled)
        assertEquals(120000L, limited.vote.problem?.retryAfterMs)
        vm.vote(VoteDirection.Down)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun earlyDetailRetryKeepsTheErrorUntilAnotherReadIsAllowed() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        val vm = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().result.complete("""{"err":{"code":"limited","http_status":429,"retry_after_ms":500}}""")
        val limited = vm.await { it.error == net.exyz.app.R.string.limited }
        vm.retry()
        assertEquals(limited.error, vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertTrue(limited.vote.waiting)
        val reopened = PostDetailViewModel(session, 12, coroutineScope = scope)
        assertEquals(limited.error, reopened.await { it.vote.waiting && !it.loading }.error)
        val ready = vm.await { !it.vote.waiting }
        assertEquals(limited.error, ready.error)
        assertFalse(ready.loading)
        assertFalse(calls.tryReceive().isSuccess)
        vm.retry()
        next().detail(0, 17)
        assertEquals(17, vm.await { it.post != null }.post?.score)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun unavailableSiteBlocksReconciliationUntilRetryAfter() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"err":{"code":"limited","http_status":503,"retry_after_ms":10000}}""")
        val limited = vm.await { it.vote.waiting || it.vote.checking }
        assertTrue(limited.vote.waiting)
        assertEquals(VoteDirection.Unknown, limited.vote.direction)
        assertEquals(10, limited.post?.score)
        vm.retryVote()
        vm.vote(VoteDirection.Down)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun downloadedPostKeepsLocalMediaOnReadFailureAndReusesOneOpeningRead() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        session.postCache.put(saved)
        val vm = PostDetailViewModel(session, 12, coroutineScope = scope, fromDownload = true)
        val read = next()
        assertEquals(saved, vm.await { it.post != null }.post)
        read.result.complete("""{"err":{"code":"network"}}""")
        val offline = vm.await { it.vote.problem != null }
        assertEquals(saved, offline.post)
        assertFalse(offline.vote.enabled)
        vm.retryVote()
        next().detail(1, 22)
        vm.await { it.vote.direction == VoteDirection.Up && it.post?.score == 22 }
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun earlierSameSessionReadCannotUndoASettledVote() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        session.postCache.put(saved)
        val first = PostDetailViewModel(session, 12, coroutineScope = scope)
        val stale = next()
        val second = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().detail(0, 22)
        second.await { it.vote.direction == VoteDirection.None }
        second.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"ok":{"direction":-1,"score":25}}""")
        first.await { it.vote.direction == VoteDirection.Down && !it.vote.pending }
        stale.detail(1, 8)
        first.vote(VoteDirection.Down)
        val undo = next("post_vote")
        assertEquals(0L, undo.op.getValue("direction").jsonPrimitive.long)
        undo.result.complete("""{"ok":{}}""")
        next().detail(0, 26)
        second.await { it.vote.direction == VoteDirection.None && it.vote.score == 26 }
        assertEquals(26, session.postCache.get(12)?.score)
    }

    @Test fun previousLoginAndStaleReadsCannotOverwriteNewerVote() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Down)
        val oldWrite = next("post_vote")
        session.switchAccount(Credentials("second", "key"))
        assertFalse(calls.tryReceive().isSuccess)
        session.switchAccount(Credentials("member", "key"))
        assertFalse(calls.tryReceive().isSuccess)
        val reopened = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().detail(0, 30)
        reopened.await { it.vote.direction == VoteDirection.None && it.post?.score == 30 }
        reopened.vote(VoteDirection.Down)
        next("post_vote").result.complete("""{"ok":{"direction":-1,"score":29}}""")
        reopened.await { it.vote.direction == VoteDirection.Down && !it.vote.pending }
        oldWrite.result.complete("""{"ok":{"direction":-1,"score":2}}""")
        session.postCache.putAll(listOf(saved))
        assertEquals(29, session.postCache.get(12)?.score)
        assertEquals(29, reopened.state.value.vote.score)
    }

    @Test fun cancelledSecondEntryLeavesFirstAbleToRecheckVote() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val asyncGateway = GalleryGateway(site, NativeClient(transport))
        try {
            val first = PostDetailViewModel(session, 12, gateway = asyncGateway, coroutineScope = firstScope)
            next().detail(1, 10)
            first.await { it.vote.direction == VoteDirection.Up }
            PostDetailViewModel(session, 12, gateway = asyncGateway, coroutineScope = secondScope)
            val cancelled = next()
            secondScope.cancel()
            val unknown = first.await { !it.vote.checking && it.vote.direction == VoteDirection.Unknown }
            assertFalse(unknown.vote.enabled)
            first.retryVote()
            next().detail(1, 10)
            assertTrue(first.await { it.vote.direction == VoteDirection.Up }.vote.enabled)
            cancelled.detail(0, 5)
            assertEquals(VoteDirection.Up, first.state.value.vote.direction)
        } finally {
            firstScope.cancel()
            secondScope.cancel()
        }
    }

    @Test fun freshRestrictedDetailEvictsPreviousPermittedCacheEntry() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        session.preferences.restoreGuest(SitePreferences(safe = true))
        val safe = saved.copy(rating = "s")
        session.postCache.put(safe)
        val vm = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().result.complete("""{"ok":{"id":12,"rating":"e","vote":0,"score":2}}""")
        vm.await { !it.loading && it.post == null }
        assertEquals(null, session.postCache.get(12))
    }

    @Test fun staleNeighborAndBookmarkCannotRestoreDeniedPostBeforeSuccessfulDetail() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        val entry = SupervisorJob()
        val first = PostDetailViewModel(session, 12, coroutineScope = CoroutineScope(entry + Dispatchers.Unconfined))
        next().result.complete("""{"err":{"code":"denied","http_status":403}}""")
        first.await { it.error == net.exyz.app.R.string.denied }
        entry.cancel()
        entry.join()

        session.postCache.put(saved)
        session.postCache.putAll(listOf(saved))
        val reopened = PostDetailViewModel(session, 12, localPostLookup = { saved }, coroutineScope = scope)
        val read = next()
        assertEquals(null, reopened.state.value.post)
        read.detail(0, 15)
        assertEquals(15, reopened.await { it.post != null }.post?.score)
        assertEquals(15, session.postCache.get(12)?.score)
    }

    @Test fun withdrawalReadDenialRevokesAllRemoteEntriesButKeepsDownload() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        session.preferences.restoreGuest(SitePreferences())
        val first = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().detail(1, 10)
        first.await { it.vote.direction == VoteDirection.Up }
        val second = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().detail(1, 10)
        second.await { it.vote.direction == VoteDirection.Up }
        val downloaded = PostDetailViewModel(session, 12, localPostLookup = { saved }, coroutineScope = scope, fromDownload = true)
        next().detail(1, 10)
        downloaded.await { it.vote.direction == VoteDirection.Up }
        second.vote(VoteDirection.Up)
        next("post_vote").result.complete("""{"ok":{}}""")
        next().result.complete("""{"err":{"code":"denied","http_status":403}}""")
        first.await { it.post == null }
        second.await { it.post == null }
        assertEquals(saved.description, downloaded.await { it.post?.description == "saved" }.post?.description)
        assertEquals(null, session.postCache.get(12))
    }

    @Test fun delayedWithdrawalReportsUnchangedSelectionWithoutReplaying() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Up)
        next("post_vote").result.complete("""{"ok":{}}""")
        next().result.complete("""{"err":{"code":"network"}}""")
        vm.await { it.vote.direction == VoteDirection.Unknown && !it.vote.checking }
        vm.retryVote()
        next().detail(1, 10)
        val vote = vm.await { it.vote.direction == VoteDirection.Up && it.vote.enabled }.vote
        assertEquals(net.exyz.app.R.string.vote_rejected, vote.problem?.message)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun aMissingSecondReadClearsTheFirstEntryButAnOfflineReadDoesNot() = runBlocking {
        val first = openSignedIn()
        val second = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().result.complete("""{"err":{"code":"network"}}""")
        assertEquals(10, second.await { it.vote.problem != null }.post?.score)
        assertEquals(10, first.state.value.post?.score)
        second.retry()
        next().result.complete("""{"err":{"code":"not_found","http_status":404}}""")
        for (entry in listOf(first, second)) {
            assertEquals(null, entry.await { it.error == net.exyz.app.R.string.not_found }.post)
        }
        assertEquals(null, session.postCache.get(12))
    }

    @Test fun authenticatedWithdrawalReadAppliesChangedRatingBeforePublishing() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        session.preferences.restoreGuest(SitePreferences(safe = true))
        val vm = PostDetailViewModel(session, 12, coroutineScope = scope)
        next().result.complete("""{"ok":{"id":12,"rating":"s","vote":1,"score":9}}""")
        vm.await { it.vote.enabled }
        vm.vote(VoteDirection.Up)
        next("post_vote").result.complete("""{"ok":{}}""")
        next().result.complete("""{"ok":{"id":12,"rating":"e","vote":0,"score":8}}""")
        assertEquals(null, vm.await { it.error == net.exyz.app.R.string.filtered_post }.post)
        assertEquals(null, session.postCache.get(12))
    }

    @Test fun missingUploaderUsesKnownUploadsOwnerForBothLocalAndFreshDetail() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        session.preferences.restoreGuest(SitePreferences(blocked = "userid:17", blockAuthors = true))
        val vm = PostDetailViewModel(session, 12, localPostLookup = { saved }, coroutineScope = scope, uploadOwner = 17)
        val read = next()
        assertEquals(null, vm.state.value.post)
        assertEquals(null, session.postCache.get(12))
        read.detail(1, 11)
        vm.await { it.error == net.exyz.app.R.string.filtered_post && !it.vote.checking }
        assertEquals(null, session.postCache.get(12))
    }

    @Test fun changedPreferencesRevokeVisiblePostWithKnownUploadsOwner() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        session.preferences.restoreGuest(SitePreferences())
        val vm = PostDetailViewModel(session, 12, coroutineScope = scope, uploadOwner = 17)
        next().detail(1, 12)
        vm.await { it.post?.score == 12 }
        session.preferences.restoreGuest(SitePreferences(blocked = "userid:17", blockAuthors = true))
        assertEquals(null, vm.await { it.error == net.exyz.app.R.string.filtered_post }.post)
        assertEquals(null, session.postCache.get(12))
        session.preferences.restoreGuest(SitePreferences())
        assertEquals(12L, vm.await { it.post != null }.post?.id)
        assertEquals(VoteDirection.Up, vm.state.value.vote.direction)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun retryAfterRetainsWithdrawalIntentUntilAnAuthenticatedRead() = runBlocking {
        val vm = openSignedIn()
        vm.vote(VoteDirection.Up)
        next("post_vote").result.complete("""{"err":{"code":"limited","http_status":503,"retry_after_ms":1}}""")
        vm.await { it.vote.problem != null && !it.vote.waiting }
        vm.retryVote()
        next().detail(1, 11)
        val vote = vm.await { it.vote.enabled }.vote
        assertEquals(net.exyz.app.R.string.vote_rejected, vote.problem?.message)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun deniedRefreshRemovesCachedRemoteContent() = runBlocking {
        val vm = openSignedIn()
        vm.retry()
        next().result.complete("""{"err":{"code":"denied","http_status":403}}""")
        vm.await { it.error == net.exyz.app.R.string.denied }
        assertEquals(null, vm.state.value.post)
        assertEquals(null, session.postCache.get(12))
    }

    @Test fun guestDetailNeverEnablesVotingEvenWhenSiteReturnsNeutral() = runBlocking {
        session.preferences.restoreGuest(SitePreferences())
        val vm = PostDetailViewModel(session, 12, coroutineScope = scope)
        next(viewer = "").detail(0, 7)
        val loaded = vm.await { it.post != null }
        assertEquals(7, loaded.post?.score)
        assertFalse(loaded.vote.enabled)
        vm.vote(VoteDirection.Up)
        assertFalse(calls.tryReceive().isSuccess)
    }

    @Test fun savedPostStaysVisibleUntilAuthenticatedDetailConfirmsVoteAndTotal() = runBlocking {
        session.switchAccount(Credentials("member", "key"))
        val vm = PostDetailViewModel(session, 12, localPostLookup = { saved }, coroutineScope = scope)
        val read = next()
        assertEquals(saved, vm.state.value.post)
        assertEquals(VoteDirection.Unknown, vm.state.value.vote.direction)
        vm.vote(VoteDirection.Up)
        read.detail(null, 11)
        val unknown = vm.await { it.post?.score == 11 }
        assertEquals(VoteDirection.Unknown, unknown.vote.direction)
        assertEquals("", unknown.post?.description)
        vm.retryVote()
        next().detail(0, 13)
        val confirmed = vm.await { it.vote.direction == VoteDirection.None }
        assertEquals(13, confirmed.post?.score)
        assertEquals(9, saved.score)
        assertFalse(calls.tryReceive().isSuccess)
    }
}
