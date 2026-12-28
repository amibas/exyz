package net.exyz.app.state

import androidx.datastore.preferences.core.emptyPreferences
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.R
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Site
import net.exyz.app.model.VoteDirection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentVoteTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private class Call(val kind: String, val user: String, val direction: String?) {
        val result = CompletableFuture<String>()
        fun reply(body: String) { result.complete(body) }
    }
    private val calls = Channel<Call>(Channel.UNLIMITED)
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            val kind = op.getValue("op").jsonPrimitive.content
            when (kind) {
                "settings" -> return """{"ok":{"id":1,"name":"viewer"}}"""
                "post" -> return """{"ok":{"id":12,"vote":0,"score":1}}"""
                "avatar_previews" -> return """{"ok":{}}"""
            }
            val call = Call(kind, username, op["direction"]?.jsonPrimitive?.content)
            calls.trySend(call).getOrThrow()
            return call.result.get(10, TimeUnit.SECONDS)
        }
        override fun cancel(requestId: Long) = Unit
    }) { it.run() }
    private val site = Site.E621
    private val session = SiteSession(
        site, scope, GalleryGateway(site, native),
        PreferencesGateway(site, SettingsRepository(InMemoryPreferencesDataStore(emptyPreferences()), scope), native),
    )
    private val gateway = CommentGateway(site, native)
    private fun thread() = requireNotNull(PostDetailViewModel(session, 12, commentGateway = gateway, coroutineScope = scope).comments)
    private suspend fun next(kind: String, user: String = "reader") = withTimeout(3_000) {
        calls.receive().also {
            assertEquals(kind, it.kind)
            assertEquals(user, it.user)
        }
    }
    private suspend fun CommentThread.await(predicate: (CommentState) -> Boolean) = withTimeout(3_000) { state.first(predicate) }
    private suspend fun login(id: Long, name: String = "reader"): Credentials {
        var saved: Credentials? = null
        val job = scope.launch { session.signIn(name, "new key") { saved = it } }
        next("verify", name).reply("""{"ok":{"id":$id,"name":"Canonical"}}""")
        job.join()
        return requireNotNull(saved)
    }
    @After fun close() { scope.cancel() }

    private fun row(id: Long = 9, owner: Long = 8, vote: String = "0", score: Int = 4, sticky: Boolean = false, hidden: Boolean = false) =
        """{"id":$id,"post_id":12,"creator_id":$owner,"creator_name":"reader","body":"Hi","created_at":"then","score":$score,"is_hidden":$hidden,"is_sticky":$sticky,"vote":$vote}"""

    @Test fun legacyViewerUsesVerifiedIdEvenWhenCreatorNameMatches() = runBlocking {
        session.switchAccount(Credentials("reader", "key", "8"))
        val thread = thread()
        val requests = List(2) { withTimeout(3000) { calls.receive() } }.associateBy { it.kind }
        requests.getValue("comments").reply("""{"ok":[${row()},${row(10, owner = 7)},${row(11, hidden = true)},${row(12, sticky = true)},${row(13, owner = 0)},${row(14, vote = "null")}]}""")
        thread.await { it.page == 1 }
        assertNull(thread.state.value.viewerId)
        thread.vote(9, VoteDirection.Up)
        assertTrue(calls.tryReceive().isFailure)
        requests.getValue("verify").reply("""{"ok":{"id":7,"name":"reader"}}""")
        val rows = thread.await { it.viewerId == 7L }.comments
        assertTrue(rows[1].canEditOrHide(7))
        assertTrue(!rows[0].canEditOrHide(7))
        assertEquals(VoteDirection.Unknown, rows.last().vote)
        for (id in 10L..14L) thread.vote(id, VoteDirection.Up)
        assertTrue(calls.tryReceive().isFailure)
        thread.vote(9, VoteDirection.Up)
        next("comment_vote").reply("""{"err":{"code":"auth","http_status":401}}""")
        thread.await { it.votes[9]?.problem?.signIn == true }
        assertEquals(7L, session.viewerId)
    }

    @Test fun failedLegacyVerificationOffersLoginAndNeverTrustsStoredId() = runBlocking {
        session.switchAccount(Credentials("reader", "key", "8"))
        val thread = thread()
        val requests = List(2) { withTimeout(3000) { calls.receive() } }.associateBy { it.kind }
        requests.getValue("comments").reply("""{"ok":[${row()}]}""")
        requests.getValue("verify").reply("""{"err":{"code":"auth","http_status":401}}""")
        val state = thread.await { it.viewerProblem?.signIn == true && it.page == 1 }
        assertNull(state.viewerId)
        assertTrue(!state.comments.single().canEditOrHide(state.viewerId))
        assertTrue(!state.comments.single().canVote(state.viewerId))
        thread.vote(9, VoteDirection.Up)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun staleListCannotExposeHiddenBodyOrRestoreVotingAfterDetailReconciliation() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(vote = "1")}]}""")
        thread.await { it.page == 1 }
        thread.load(reset = true)
        val old = next("comments")
        thread.vote(9, VoteDirection.Up)
        next("comment_vote").reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row(hidden = true)}}""")
        thread.await { it.comments.single().hidden }
        old.reply("""{"ok":[${row(vote = "1")}]}""")
        val refreshed = thread.await { !it.loading }
        assertTrue(refreshed.comments.single().hidden)
        assertEquals("", refreshed.comments.single().body)
        assertTrue(!refreshed.comments.single().canQuote)
    }

    @Test fun stickyAllowsOnlyWithdrawalAndHiddenRefetchSuppressesFurtherActions() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(sticky = true, vote = "-1")}]}""")
        thread.await { it.page == 1 }
        thread.vote(9, VoteDirection.Up)
        thread.vote(9, VoteDirection.Down)
        val undo = next("comment_vote")
        assertEquals("0", undo.direction)
        undo.reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row(hidden = true)}}""")
        val updated = thread.await { it.votes[9]?.direction == VoteDirection.None && it.votes[9]?.pending == false }
        assertTrue(updated.comments.single().hidden)
        thread.vote(9, VoteDirection.Down)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun siteReleaseClearsDraftAndPendingVoteEvenBeforeNavigationDisposesEntry() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row()}]}""")
        thread.await { it.page == 1 }
        thread.updateDraft("secret")
        thread.vote(9, VoteDirection.Down)
        val pending = next("comment_vote")
        session.release()
        pending.reply("""{"ok":{"score":3,"direction":-1}}""")
        assertEquals("", thread.state.value.draft)
        assertTrue(thread.state.value.comments.isEmpty())
        assertTrue(thread.state.value.votes.isEmpty())
        assertNull(session.viewerId)
    }

    @Test fun onePendingVoteAcrossEntriesAndNoLateSettlementAfterAccountSwitch() = runBlocking {
        login(7)
        val first = thread()
        next("comments").reply("""{"ok":[${row()}]}""")
        first.await { it.page == 1 }
        val second = thread()
        next("comments").reply("""{"ok":[${row()}]}""")
        second.await { it.page == 1 }
        first.vote(9, VoteDirection.Down)
        val old = next("comment_vote")
        second.vote(9, VoteDirection.Up)
        assertEquals(VoteDirection.Down, second.state.value.votes.getValue(9).direction)
        first.updateDraft("A")
        login(8, "other")
        repeat(2) { next("comments", "other").reply("""{"ok":[]}""") }
        first.await { it.viewerId == 8L && it.page == 1 }
        login(7)
        repeat(2) { next("comments").reply("""{"ok":[${row(score = 19)}]}""") }
        first.await { it.viewerId == 7L && it.page == 1 }
        old.reply("""{"ok":{"score":2,"direction":-1}}""")
        assertEquals(19, first.state.value.comments.single().score)
        assertEquals("", first.state.value.draft)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun staleLoginCannotReplaceRestoredCredentialsAndUnknownAccountCannotKeepDraft() = runBlocking {
        session.switchAccount(Credentials("reader", "old"))
        val thread = thread()
        val requests = List(2) { withTimeout(3000) { calls.receive() } }.associateBy { it.kind }
        requests.getValue("comments").reply("""{"ok":[]}""")
        thread.await { it.page == 1 }
        thread.updateDraft("unknown")
        login(7)
        next("comments").reply("""{"ok":[]}""")
        requests.getValue("verify").reply("""{"ok":{"id":123,"name":"old"}}""")
        assertEquals("", thread.await { it.page == 1 }.draft)
        assertEquals(7L, session.viewerId)
        var saved: Credentials? = null
        val login = scope.launch { session.signIn("another", "key") { saved = it } }
        val pending = next("verify", "another")
        session.switchAccount(Credentials.ANONYMOUS)
        next("comments", "").reply("""{"ok":[${row(vote = "1")}]}""")
        pending.reply("""{"ok":{"id":8,"name":"another"}}""")
        login.join()
        assertNull(saved)
        assertNull(session.viewerId)
        assertEquals(VoteDirection.Unknown, thread.await { it.page == 1 }.comments.single().vote)
    }

    @Test fun olderRefreshCannotOverwriteSettledVoteOrRemoveRetryLimit() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row()},${row(10)}]}""")
        thread.await { it.page == 1 }
        thread.vote(9, VoteDirection.Up)
        val change = next("comment_vote")
        thread.load(reset = true)
        val old = next("comments")
        thread.vote(10, VoteDirection.Down)
        next("comment_vote").reply("""{"err":{"code":"limited","http_status":503,"retry_after_ms":120000}}""")
        thread.await { it.votes[10]?.waiting == true }
        change.reply("""{"ok":{"score":9,"direction":1}}""")
        thread.await { it.votes[9]?.confirmed?.score == 9 }
        old.reply("""{"ok":[${row()},${row(10)}]}""")
        val fresh = thread.await { !it.loading }
        assertEquals(9, fresh.comments.first().score)
        assertEquals(VoteDirection.Up, fresh.votes.getValue(9).direction)
        assertTrue(fresh.votes.getValue(10).waiting)
        thread.vote(10, VoteDirection.Up)
        thread.retryVote(10)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun unconfirmedWriteBlocksVotingUntilAuthenticatedReadSucceeds() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row()}]}""")
        thread.await { it.page == 1 }
        thread.vote(9, VoteDirection.Down)
        next("comment_vote").reply("""{"err":{"code":"bad_request","http_status":422}}""")
        next("comment").reply("""{"err":{"code":"network"}}""")
        thread.await { it.votes[9]?.problem?.message == R.string.vote_uncertain && it.votes[9]?.checking == false }
        thread.vote(9, VoteDirection.Down)
        thread.retryVote(9)
        next("comment").reply("""{"ok":${row(vote = "-1", score = 3)}}""")
        val settled = thread.await { it.votes[9]?.enabled == true }
        assertEquals(VoteDirection.Down, settled.comments.single().vote)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun commentVotesSwitchUndoRollbackAndReconcileWithoutReplay() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[{"id":9,"post_id":12,"creator_id":8,"creator_name":"Artist","body":"Hi","created_at":"then","score":4,"is_hidden":false,"vote":-1,"warning_type":"warning","updated_at":"now"}]}""")
        val row = thread.await { it.page == 1 }.comments.single()
        assertEquals("warning", row.warningType)
        assertEquals("now", row.updatedAt)
        assertEquals(VoteDirection.Down, row.vote)
        thread.vote(9, VoteDirection.Up)
        repeat(10) { thread.vote(9, VoteDirection.Up) }
        val change = next("comment_vote")
        assertEquals("1", change.direction)
        assertEquals(6, thread.state.value.votes.getValue(9).score)
        change.reply("""{"ok":{"score":8,"direction":1}}""")
        thread.await { it.comments.single().score == 8 && !it.votes.getValue(9).pending }
        thread.vote(9, VoteDirection.Up)
        val undo = next("comment_vote")
        assertEquals("0", undo.direction)
        undo.reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":{"id":9,"post_id":12,"creator_id":8,"creator_name":"Artist","body":"Hi","created_at":"then","score":7,"is_hidden":false,"vote":0}}""")
        thread.await { it.votes.getValue(9).direction == VoteDirection.None }
        thread.vote(9, VoteDirection.Down)
        next("comment_vote").reply("""{"err":{"code":"denied","http_status":403}}""")
        val rejected = thread.await { it.votes.getValue(9).problem?.message == R.string.vote_denied }
        assertEquals(7, rejected.votes.getValue(9).score)
        assertEquals(VoteDirection.None, rejected.votes.getValue(9).direction)
        thread.vote(9, VoteDirection.Down)
        next("comment_vote").reply("""{"err":{"code":"network"}}""")
        next("comment").reply("""{"ok":{"id":9,"post_id":12,"creator_id":8,"creator_name":"Artist","body":"Hi","created_at":"then","score":6,"is_hidden":false,"vote":-1}}""")
        thread.await { it.votes.getValue(9).direction == VoteDirection.Down && !it.votes.getValue(9).checking }
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun verifiedReauthenticationKeepsDraftAcrossRenameButSwitchWithSameNameDropsIt() = runBlocking {
        val stored = login(7)
        assertEquals("reader", stored.username)
        assertNull(stored.accountId)
        assertEquals(7L, session.viewerId)
        val thread = thread()
        next("comments").reply("""{"ok":[]}""")
        thread.await { it.page == 1 }.also { thread.updateDraft("Private draft") }
        thread.send()
        next("create_comment").reply("""{"err":{"code":"auth","http_status":401}}""")
        thread.await { it.sendError == R.string.auth_error }
        val generation = session.accountGeneration
        val oldEpoch = session.epoch.get()
        login(7, "renamed")
        next("comments", "renamed").reply("""{"ok":[]}""")
        assertEquals("Private draft", thread.await { it.page == 1 }.draft)
        assertTrue(session.epoch.get() > oldEpoch)
        assertEquals(generation, session.accountGeneration)
        login(8, "renamed")
        next("comments", "renamed").reply("""{"ok":[]}""")
        assertEquals("", thread.await { it.page == 1 }.draft)
        assertTrue(session.accountGeneration > generation)
        assertTrue(calls.tryReceive().isFailure)
    }
}
