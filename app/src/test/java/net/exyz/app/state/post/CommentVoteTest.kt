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
import kotlinx.coroutines.job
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
    private class Call(val kind: String, val user: String, val direction: String?, val page: String?) {
        val result = CompletableFuture<String>()
        fun reply(body: String) { result.complete(body) }
    }
    private val calls = Channel<Call>(Channel.UNLIMITED)
    private var settingsId = 1L
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val op = Json.parseToJsonElement(opJson).jsonObject
            val kind = op.getValue("op").jsonPrimitive.content
            when (kind) {
                "settings" -> return """{"ok":{"id":$settingsId,"name":"viewer"}}"""
                "post" -> return """{"ok":{"id":12,"vote":0,"score":1}}"""
                "avatar_previews" -> return """{"ok":{}}"""
            }
            val call = Call(kind, username, op["direction"]?.jsonPrimitive?.content, op["page"]?.jsonPrimitive?.content)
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

    @Test fun hideConfirmsOwnershipAndSurvivesOlderRefreshWithoutRevealingText() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)},${row(10, owner = 8)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(10)
        assertNull(thread.state.value.hideId)
        thread.requestHide(9)
        assertEquals(9L, thread.state.value.hideId)
        thread.cancelHide()
        assertTrue(calls.tryReceive().isFailure)
        thread.requestHide(9)
        thread.load(reset = true)
        val old = next("comments")
        thread.confirmHide()
        val hide = next("hide_comment")
        thread.confirmHide()
        assertTrue(calls.tryReceive().isFailure)
        hide.reply("""{"ok":${row(owner = 7, hidden = true)}}""")
        thread.await { it.comments.first().hidden }
        old.reply("""{"ok":[${row(owner = 7)},${row(10, owner = 8)}]}""")
        val updated = thread.await { !it.loading }
        assertTrue(updated.comments.first().hidden)
        assertEquals("", updated.comments.first().body)
        assertTrue(!updated.comments.first().canQuote)
        thread.load(reset = true)
        next("comments").reply("""{"ok":[${row(10, owner = 8)}]}""")
        val absent = thread.await { !it.loading }
        assertTrue(absent.comments.first().hidden)
        assertEquals("", absent.comments.first().body)
    }

    @Test fun hideRequiresVerifiedOwnerAndRejectsWarnedOrHiddenComments() = runBlocking {
        settingsId = 7
        session.switchAccount(Credentials("reader", "key", "7"))
        val thread = thread()
        val requests = List(2) { withTimeout(3000) { calls.receive() } }.associateBy { it.kind }
        val warned = row(id = 10, owner = 7).dropLast(1) + ",\"warning_type\":\"warning\"}"
        requests.getValue("comments").reply("""{"ok":[${row(owner = 7)},$warned,${row(11, owner = 7, hidden = true)},${row(12, owner = 8)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        assertNull(thread.state.value.hideId)
        requests.getValue("verify").reply("""{"ok":{"id":7,"name":"reader"}}""")
        thread.await { it.viewerId == 7L }
        for (id in 10L..12L) thread.requestHide(id)
        assertNull(thread.state.value.hideId)
        thread.requestHide(9)
        assertEquals(9L, thread.state.value.hideId)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun closingAfterDeniedPaginationRequiresStatusCheckForTheInterruptedHide() = runBlocking {
        login(7)
        val first = thread()
        val rows = (1L..10L).joinToString { row(it, owner = 7) }
        next("comments").reply("""{"ok":[$rows]}""")
        first.await { it.hasMore }
        first.load(reset = false)
        val page = next("comments")
        first.requestHide(9)
        first.confirmHide()
        val interrupted = next("hide_comment")
        page.reply("""{"err":{"code":"denied","http_status":403}}""")
        assertNull(first.await { it.error == R.string.denied }.hideId)
        first.reset()
        val reopened = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        reopened.await { it.page == 1 }
        reopened.requestHide(9)
        assertEquals(9L, reopened.state.value.hideId)
        assertTrue(reopened.state.value.hideUncertain)
        reopened.confirmHide()
        val check = next("comment")
        interrupted.reply("""{"ok":${row(owner = 7)}}""")
        reopened.confirmHide()
        check.reply("""{"ok":${row(owner = 7, hidden = true)}}""")
        assertEquals("", reopened.await { it.comments.single().hidden }.comments.single().body)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun onlyTheWritingEntryCanInterruptHideAfterAnotherThreadPublishesAWarning() = runBlocking {
        login(7)
        val author = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        author.await { it.page == 1 }
        author.requestHide(9)
        author.confirmHide()
        val write = next("hide_comment")
        val observer = thread()
        val warned = row(owner = 7).dropLast(1) + ""","warning_type":"warning"}"""
        next("comments").reply("""{"ok":[$warned]}""")
        assertNull(author.await { it.comments.single().warningType == "warning" }.hideId)
        observer.reset()

        val reader = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        reader.await { it.page == 1 }
        reader.requestHide(9)
        assertNull(reader.state.value.hideId)
        author.reset()
        reader.requestHide(9)
        assertTrue(reader.state.value.hideUncertain)
        reader.confirmHide()
        val status = next("comment")
        write.reply("""{"ok":${row(owner = 7, hidden = true)}}""")
        status.reply("""{"ok":${row(owner = 7)}}""")
        assertEquals(R.string.comment_hide_not_hidden, reader.await { !it.hidePending }.hideError)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun uncertainHideRemainsAReadbackAfterSameAccountRenewal() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        thread.confirmHide()
        next("hide_comment").reply("""{"err":{"code":"limited","http_status":503}}""")
        thread.await { it.hideUncertain }
        login(7)
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        assertTrue(thread.state.value.hideUncertain)
        thread.confirmHide()
        next("comment").reply("""{"ok":${row(owner = 7, hidden = true)}}""")
        assertTrue(thread.await { it.comments.single().hidden }.comments.single().body.isEmpty())
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun unavailableHideChecksStatusAndPublishesANewWarningBeforeAnotherWrite() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        thread.confirmHide()
        next("hide_comment").reply("""{"err":{"code":"limited","http_status":503}}""")
        assertTrue(thread.await { !it.hidePending }.hideUncertain)
        thread.confirmHide()
        val warned = row(owner = 7).dropLast(1) + ""","warning_type":"warning"}"""
        next("comment").reply("""{"ok":$warned}""")
        assertEquals("warning", thread.await { !it.hidePending }.comments.single().warningType)
        assertNull(thread.state.value.hideId)
        thread.requestHide(9)
        assertNull(thread.state.value.hideId)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun hideValidationRejectsWithoutAnAutomaticReadOrAnotherWrite() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        thread.confirmHide()
        next("hide_comment").reply("""{"err":{"code":"bad_request","http_status":422}}""")
        val rejected = thread.await { !it.hidePending }
        assertEquals(R.string.comment_hide_rejected, rejected.hideError)
        assertTrue(!rejected.hideUncertain)
        assertEquals("Hi", rejected.comments.single().body)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun hideRetryAfterAndUnconfirmedCheckNeverReplayWrite() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        thread.confirmHide()
        next("hide_comment").reply("""{"err":{"code":"limited","http_status":429,"retry_after_ms":120000}}""")
        thread.await { it.hideWaitMs == 120000L }
        thread.cancelHide()
        thread.requestHide(9)
        assertTrue(thread.state.value.hideWaitMs > 0)
        thread.confirmHide()
        assertTrue(calls.tryReceive().isFailure)
        assertTrue(!thread.state.value.comments.single().hidden)
    }

    @Test fun unconfirmedHideRequiresReadEvenAfterCancelAndCanRetryOnlyIfStillVisible() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        thread.confirmHide()
        next("hide_comment").reply("""{"err":{"code":"decode"}}""")
        thread.await { it.hideUncertain }
        thread.cancelHide()
        thread.reset()
        thread.open(12)
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        assertTrue(thread.state.value.hideUncertain)
        thread.confirmHide()
        next("comment").reply("""{"ok":${row(owner = 7)}}""")
        thread.await { !it.hidePending && !it.hideUncertain }
        assertTrue(!thread.state.value.comments.single().hidden)
        thread.confirmHide()
        next("hide_comment").reply("""{"err":{"code":"denied","http_status":403}}""")
        thread.await { it.hideError == R.string.comment_hide_denied }
        assertTrue(!thread.state.value.comments.single().hidden)
    }

    @Test fun ambiguousHideChecksBeforeAnotherWriteAndSessionChangeDropsResult() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(owner = 7)}]}""")
        thread.await { it.page == 1 }
        thread.requestHide(9)
        thread.confirmHide()
        next("hide_comment").reply("""{"err":{"code":"network"}}""")
        thread.await { it.hideUncertain }
        assertTrue(!thread.state.value.comments.single().hidden)
        thread.confirmHide()
        val check = next("comment")
        login(8, "other")
        check.reply("""{"ok":${row(owner = 7, hidden = true)}}""")
        assertTrue(thread.state.value.comments.isEmpty())
        assertNull(thread.state.value.hideId)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun deniedRefreshRemovesOldDiscussionWhileOfflineKeepsIt() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row()}]}""")
        thread.await { it.page == 1 }
        thread.load(reset = true)
        next("comments").reply("""{"err":{"code":"network"}}""")
        assertEquals("Hi", thread.await { !it.loading && it.error != null }.comments.single().body)
        thread.load(reset = true)
        next("comments").reply("""{"err":{"code":"denied","http_status":403}}""")
        assertTrue(thread.await { !it.loading && it.error == R.string.denied }.comments.isEmpty())
    }

    @Test fun deniedNextPageRetriesFromTheBeginning() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${(1L..10L).joinToString { row(id = it) }}]}""")
        thread.await { it.page == 1 }
        thread.load(reset = false)
        next("comments").also { assertEquals("2", it.page) }.reply("""{"err":{"code":"denied","http_status":403}}""")
        val denied = thread.await { it.error == R.string.denied }
        assertTrue(denied.comments.isEmpty())
        thread.load(denied.failedReset)
        assertTrue(thread.state.value.loading)
        next("comments").also { assertEquals("1", it.page) }.reply("""{"ok":[${row(12)}]}""")
        assertEquals(12L, thread.await { !it.loading }.comments.single().id)
    }

    @Test fun commentListRespectsFullRetryAfterAndRetriesTheFailedPage() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${(1L..10L).joinToString { row(id = it) }}]}""")
        thread.await { it.page == 1 }
        thread.load(reset = false)
        next("comments").reply("""{"err":{"code":"limited","http_status":503,"retry_after_ms":120000}}""")
        val limited = thread.await { !it.loading && it.listWaitMs > 0 }
        assertEquals(120_000L, limited.listWaitMs)
        assertTrue(!limited.failedReset)
        thread.load(reset = false)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun newerDuplicatePreservesPositionAndWithdrawsTheDisplayedVote() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${(1L..10L).joinToString { row(id = it) }}]}""")
        thread.await { it.page == 1 }
        thread.load(reset = false)
        next("comments").reply("""{"ok":[${row(id = 9, vote = "1", score = 8)},${row(id = 11)}]}""")
        val updated = thread.await { it.page == 2 }
        assertEquals((1L..11L).toList(), updated.comments.map { it.id })
        assertEquals(VoteDirection.Up, updated.comments[8].vote)
        thread.vote(9, VoteDirection.Up)
        val undo = next("comment_vote")
        assertEquals("0", undo.direction)
        undo.reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row(id = 9, vote = "1", score = 8)}}""")
        assertEquals(R.string.vote_rejected, thread.await { !it.votes.getValue(9).checking }.votes.getValue(9).problem?.message)
    }

    @Test fun commentVoteCooldownSurvivesTheLastReaderClosing() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row()}]}""")
        thread.await { it.page == 1 }
        thread.vote(9, VoteDirection.Down)
        next("comment_vote").reply("""{"err":{"code":"limited","http_status":429,"retry_after_ms":120000}}""")
        thread.await { it.votes[9]?.waiting == true }
        thread.reset()
        thread.open(12)
        next("comments").reply("""{"ok":[${row()}]}""")
        assertTrue(thread.await { it.page == 1 }.votes.getValue(9).waiting)
        thread.vote(9, VoteDirection.Down)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun newerDuplicatePageRedactsHiddenCommentWhileVoteIsPending() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${(1L..10L).joinToString { row(id = it) }}]}""")
        thread.await { it.page == 1 }
        thread.vote(9, VoteDirection.Up)
        val pending = next("comment_vote")
        thread.load(reset = false)
        next("comments").reply("""{"ok":[${row(id = 9, hidden = true)}]}""")
        val updated = thread.await { it.page == 2 }
        assertTrue(updated.comments.first { it.id == 9L }.hidden)
        assertEquals("", updated.comments.first { it.id == 9L }.body)
        pending.reply("""{"ok":{"score":5,"direction":1}}""")
    }

    @Test fun legacyViewerUsesVerifiedIdEvenWhenCreatorNameMatches() = runBlocking {
        settingsId = 8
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
        settingsId = 8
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
        assertTrue(first.state.value.comments.isEmpty())
        assertTrue(second.state.value.comments.isEmpty())
        login(7)
        val reopened = thread()
        next("comments").reply("""{"ok":[${row(score = 19)}]}""")
        reopened.await { it.page == 1 }
        old.reply("""{"ok":{"score":2,"direction":-1}}""")
        assertEquals(19, reopened.state.value.comments.single().score)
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
        requests.getValue("verify").reply("""{"ok":{"id":123,"name":"old"}}""")
        assertEquals("", thread.state.value.draft)
        assertEquals(7L, session.viewerId)
        var saved: Credentials? = null
        val login = scope.launch { session.signIn("another", "key") { saved = it } }
        val pending = next("verify", "another")
        session.switchAccount(Credentials.ANONYMOUS)
        pending.reply("""{"ok":{"id":8,"name":"another"}}""")
        login.join()
        assertNull(saved)
        assertNull(session.viewerId)
        assertTrue(thread.state.value.comments.isEmpty())
    }

    @Test fun closingLastReaderDuringVoteDoesNotStrandItBehindAnotherCommentsCooldown() = runBlocking {
        login(7)
        val thread = thread()
        val rows = """{"ok":[${row()},${row(10)}]}"""
        next("comments").reply(rows)
        thread.await { it.page == 1 }
        val running = scope.coroutineContext.job.children.toSet()
        thread.vote(9, VoteDirection.Up)
        val delayed = next("comment_vote")
        val inFlight = scope.coroutineContext.job.children.filterNot { it in running }.toList()
        thread.vote(10, VoteDirection.Down)
        next("comment_vote").reply("""{"err":{"code":"limited","http_status":429,"retry_after_ms":120000}}""")
        thread.await { it.votes[10]?.waiting == true }
        thread.reset()
        delayed.reply("""{"ok":{"direction":1,"score":5}}""")
        withTimeout(3000) { inFlight.forEach { it.join() } }
        thread.open(12)
        next("comments").reply("""{"ok":[${row(vote = "1", score = 5)},${row(10)}]}""")
        val reopened = thread.await { it.page == 1 }
        assertTrue(reopened.votes.getValue(10).waiting)
        assertTrue(reopened.votes.getValue(9).enabled)
        thread.vote(9, VoteDirection.Down)
        next("comment_vote").reply("""{"ok":{"direction":-1,"score":3}}""")
        assertEquals(3, thread.await { !it.votes.getValue(9).pending }.comments.first().score)
    }

    @Test fun delayedCommentWithdrawalReportsUnchangedSelectionWithoutReplaying() = runBlocking {
        login(7)
        val thread = thread()
        next("comments").reply("""{"ok":[${row(vote = "1")}]}""")
        thread.await { it.page == 1 }
        thread.vote(9, VoteDirection.Up)
        next("comment_vote").reply("""{"ok":{}}""")
        next("comment").reply("""{"err":{"code":"network"}}""")
        thread.await { !it.votes.getValue(9).checking && it.votes.getValue(9).problem != null }
        thread.retryVote(9)
        next("comment").reply("""{"ok":${row(vote = "1")}}""")
        val vote = thread.await { it.votes.getValue(9).enabled }.votes.getValue(9)
        assertEquals(VoteDirection.Up, vote.direction)
        assertEquals(R.string.vote_rejected, vote.problem?.message)
        assertTrue(calls.tryReceive().isFailure)
    }
    @Test fun delayedWithdrawalSurvivesACommentCooldownUntilTheNextListRead() = runBlocking {
        login(7)
        val thread = thread()
        val selected = """{"ok":[${row(vote = "1")}]}"""
        next("comments").reply(selected)
        thread.await { it.page == 1 }
        thread.vote(9, VoteDirection.Up)
        next("comment_vote").reply("""{"err":{"code":"limited","http_status":503,"retry_after_ms":1}}""")
        thread.await { it.votes[9]?.problem != null && it.votes[9]?.waiting == false }
        thread.load(reset = true)
        next("comments").reply(selected)
        val vote = thread.await { !it.loading }.votes.getValue(9)
        assertEquals(VoteDirection.Up, vote.direction)
        assertEquals(R.string.vote_rejected, vote.problem?.message)
        assertTrue(calls.tryReceive().isFailure)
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
        val confirmed = thread.await { it.votes.getValue(9).direction == VoteDirection.Down && !it.votes.getValue(9).checking }
        assertNull(confirmed.votes.getValue(9).problem)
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
        assertEquals("", thread.state.value.draft)
        assertTrue(session.accountGeneration > generation)
        assertTrue(calls.tryReceive().isFailure)
    }
}
