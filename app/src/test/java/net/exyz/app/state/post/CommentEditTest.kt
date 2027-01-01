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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.R
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Site
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentEditTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private class Call(opJson: String, val user: String) {
        val op = Json.parseToJsonElement(opJson).jsonObject
        val kind = op.getValue("op").jsonPrimitive.content
        val result = CompletableFuture<String>()
        fun reply(body: String) { result.complete(body) }
    }
    private val calls = Channel<Call>(Channel.UNLIMITED)
    private var viewer = 7L
    private var verificationFails = false
    private val native = NativeClient(object : NativeBridgeTransport {
        override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
            val call = Call(opJson, username)
            when (call.kind) {
                "verify" -> return if (verificationFails) """{"err":{"code":"auth","http_status":401}}"""
                    else """{"ok":{"id":$viewer,"name":"reader"}}"""
                "settings" -> return """{"ok":{"id":$viewer,"name":"reader"}}"""
                "post" -> return """{"ok":{"id":12,"vote":0,"score":1}}"""
                "avatar_previews" -> return """{"ok":{}}"""
            }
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
    private suspend fun next(kind: String) = withTimeout(3_000) {
        calls.receive().also {
            assertEquals(kind, it.kind)
            assertEquals("reader", it.user)
        }
    }
    private suspend fun CommentThread.await(predicate: (CommentState) -> Boolean) = withTimeout(3_000) { state.first(predicate) }
    private suspend fun login(id: Long = 7) {
        viewer = id
        session.signIn("reader", "key") {}
    }
    private fun row(id: Long = 9, owner: Long = 7, body: String = "[b]Hi[/b]", extra: String = "") =
        """{"id":$id,"post_id":12,"creator_id":$owner,"creator_name":"reader","body":${JsonPrimitive(body)},"created_at":"then","score":4,"is_hidden":false,"vote":0$extra}"""
    private suspend fun thread(rows: String = row()): CommentThread {
        val vm = PostDetailViewModel(session, 12, commentGateway = CommentGateway(site, native), coroutineScope = scope)
        val thread = requireNotNull(vm.comments)
        next("comments").reply("""{"ok":[$rows]}""")
        thread.await { it.page == 1 }
        return thread
    }
    @After fun close() { scope.cancel() }

    @Test fun editConfirmsOnlyMatchingReadbackAndPreservesPositionAcrossStaleRefresh() = runBlocking {
        login()
        val thread = thread("${row(1)},${row()},${row(2)}")
        val other = thread(row())
        other.load(reset = true)
        val old = next("comments")
        thread.updateDraft("Reply")
        thread.edit(9)
        thread.updateDraft("x".repeat(10_001))
        assertFalse(thread.state.value.canSend)
        thread.send()
        thread.updateDraft("x".repeat(10_000))
        assertTrue(thread.state.value.canSend)
        thread.updateDraft("  new\r\ntext  ")
        thread.send()
        val write = next("update_comment")
        assertEquals(JsonPrimitive(9), write.op["id"])
        assertEquals(JsonPrimitive("new\ntext"), write.op["body"])
        thread.send()
        thread.cancelEdit()
        thread.edit(2)
        thread.quote(1)
        thread.updateDraft("changed during send")
        assertEquals("  new\ntext  ", thread.state.value.draft)
        write.reply("""{"ok":{}}""")
        val read = next("comment")
        assertEquals(JsonPrimitive(9), read.op["id"])
        assertEquals("[b]Hi[/b]", thread.state.value.comments[1].body)
        read.reply("""{"ok":${row(body = "new\ntext", extra = ",\"updated_at\":\"now\",\"is_sticky\":true")}}""")
        val saved = thread.await { !it.sending }
        assertEquals(listOf(1L, 9L, 2L), saved.comments.map { it.id })
        assertEquals("new\ntext", saved.comments[1].body)
        assertEquals("now", saved.comments[1].updatedAt)
        assertTrue(saved.comments[1].isSticky)
        assertEquals("Reply", saved.draft)
        assertNull(saved.editingId)
        assertNull(saved.sentId)
        old.reply("""{"ok":[${row()}]}""")
        assertEquals("new\ntext", other.await { !it.loading }.comments.single().body)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun readingWhileEditIsPendingDoesNotCancelSaveAndHiddenReadbackDisablesActions() = runBlocking {
        login()
        val thread = thread("${row()},${row(10)}")
        thread.edit(9)
        thread.updateDraft("Correction")
        thread.send()
        val write = next("update_comment")
        thread.load(reset = true)
        next("comments").reply("""{"ok":[${row()},${row(10)}]}""")
        thread.await { !it.loading }
        thread.requestHide(10)
        assertEquals(10L, thread.state.value.hideId)
        thread.cancelHide()
        write.reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row().replace("false", "true")}}""")
        val hidden = thread.await { !it.sending }
        assertTrue(hidden.comments.first().hidden)
        assertEquals("", hidden.comments.first().body)
        assertEquals("Correction", hidden.draft)
        assertFalse(hidden.canSend)
        thread.cancelEdit()
        thread.requestHide(9)
        assertNull(thread.state.value.hideId)
    }

    @Test fun readbackPublishesHiddenOrWarnedCommentEvenWhenEditIsUnconfirmed() = runBlocking {
        login()
        val thread = thread()
        thread.updateDraft("reply")
        thread.edit(9)
        thread.updateDraft("changed")
        thread.send()
        next("update_comment").reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row(extra = ",\"warning_type\":\"warning\"")}}""")
        val warned = thread.await { !it.sending }
        assertEquals("warning", warned.comments.single().warningType)
        assertEquals("changed", warned.draft)
        assertFalse(warned.canSend)
        thread.cancelEdit()
        assertEquals("reply", thread.state.value.draft)
    }

    @Test fun refreshRechecksEligibilityBeforeSaveWithoutReplacingInput() = runBlocking {
        login()
        val thread = thread()
        thread.updateDraft("reply")
        thread.edit(9)
        thread.updateDraft("changed")
        thread.load(reset = true)
        val read = next("comments")
        thread.send()
        assertTrue(calls.tryReceive().isFailure)
        read.reply("""{"ok":[${row(extra = ",\"warning_type\":\"warning\"")}]}""")
        val warned = thread.await { !it.loading }
        assertEquals("changed", warned.draft)
        assertFalse(warned.canSend)
        thread.send()
        assertTrue(calls.tryReceive().isFailure)
        thread.cancelEdit()
        assertEquals("reply", thread.state.value.draft)
    }

    @Test fun editAndHideExcludeEachOtherAcrossOpenDiscussions() = runBlocking {
        login()
        val editor = thread()
        val hider = thread()
        hider.requestHide(9)
        hider.confirmHide()
        val hide = next("hide_comment")
        editor.edit(9)
        assertNull(editor.state.value.editingId)
        hide.reply("""{"err":{"code":"network"}}""")
        hider.await { !it.hidePending && it.hideUncertain }
        hider.cancelHide()
        editor.edit(9)
        assertNull(editor.state.value.editingId)
        hider.requestHide(9)
        hider.confirmHide()
        next("comment").reply("""{"ok":${row()}}""")
        hider.await { !it.hidePending && !it.hideUncertain }
        hider.cancelHide()
        editor.edit(9)
        editor.updateDraft("new")
        hider.requestHide(9)
        editor.requestHide(9)
        assertNull(editor.state.value.hideId)
        editor.send()
        val save = next("update_comment")
        hider.confirmHide()
        assertFalse(hider.state.value.hidePending)
        hider.cancelHide()
        hider.requestHide(9)
        assertNull(hider.state.value.hideId)
        assertTrue(calls.tryReceive().isFailure)
        save.reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row(body = "new")}}""")
        editor.await { !it.sending }
        hider.requestHide(9)
        assertEquals(9L, hider.state.value.hideId)
    }

    @Test fun hiddenResultDuringEditingDisablesSaveButRetainsBothDrafts() = runBlocking {
        login()
        val editor = thread()
        val hider = thread()
        editor.updateDraft("reply")
        editor.edit(9)
        editor.updateDraft("correction")
        hider.requestHide(9)
        hider.confirmHide()
        next("hide_comment").reply("""{"ok":${row().replace("\"is_hidden\":false", "\"is_hidden\":true")}}""")
        val hidden = editor.await { it.comments.single().hidden }
        assertEquals("", hidden.comments.single().body)
        assertEquals("correction", hidden.draft)
        assertFalse(hidden.canSend)
        editor.send()
        assertTrue(calls.tryReceive().isFailure)
        editor.cancelEdit()
        assertEquals("reply", editor.state.value.draft)
    }

    @Test fun pendingEditCannotBeDuplicatedFromAnotherOpenEntry() = runBlocking {
        login()
        val first = thread()
        val second = thread()
        first.edit(9)
        second.edit(9)
        first.updateDraft("first")
        second.updateDraft("second")
        first.send()
        val pending = next("update_comment")
        assertFalse(second.state.value.canSend)
        second.send()
        assertFalse(second.state.value.sending)
        assertTrue(calls.tryReceive().isFailure)
        pending.reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row(body = "first")}}""")
        first.await { !it.sending }
        second.await { it.canSend }
        second.send()
        next("update_comment").reply("""{"err":{"code":"denied","http_status":403}}""")
        assertEquals(R.string.comment_edit_denied, second.await { !it.sending }.sendError)
        assertEquals("second", second.state.value.draft)
    }

    @Test fun failedReadbackRetainsEditableTextAndRetryChecksBeforeAnotherPatch() = runBlocking {
        login()
        val thread = thread()
        thread.edit(9)
        thread.updateDraft("changed")
        thread.send()
        next("update_comment").reply("""{"ok":{}}""")
        next("comment").reply("""{"err":{"code":"network"}}""")
        val failed = thread.await { !it.sending }
        assertFalse(9L in failed.pendingEdits)
        assertEquals("changed", failed.draft)
        assertEquals("[b]Hi[/b]", failed.comments.single().body)
        assertEquals(R.string.comment_edit_unconfirmed, failed.sendError)
        thread.updateDraft("changed further")
        thread.send()
        next("comment").reply("""{"ok":${row(body = "changed")}}""")
        val checked = thread.await { !it.sending }
        assertFalse(9L in checked.pendingEdits)
        assertEquals("changed further", checked.draft)
        assertEquals(9L, checked.editingId)
        assertTrue(calls.tryReceive().isFailure)
        thread.send()
        next("update_comment").reply("""{"err":{"code":"bad_request","http_status":422}}""")
        val rejected = thread.await { !it.sending }
        assertFalse(9L in rejected.pendingEdits)
        assertEquals(R.string.comment_edit_rejected, rejected.sendError)
        thread.send()
        next("update_comment").reply("""{"err":{"code":"network"}}""")
        next("comment").reply("""{"ok":${row(body = "changed further")}}""")
        val finished = thread.await { !it.sending }
        assertFalse(9L in finished.pendingEdits)
        assertNull(finished.editingId)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun unavailablePatchRequiresReadbackBeforeAnotherWrite() = runBlocking {
        login()
        val thread = thread()
        thread.edit(9)
        thread.updateDraft("changed")
        thread.send()
        next("update_comment").reply("""{"err":{"code":"limited","http_status":503}}""")
        val failure = thread.await { !it.sending }
        assertEquals("changed", failure.edit?.unconfirmedBody)
        thread.send()
        next("comment").reply("""{"ok":${row(body = "changed")}}""")
        assertNull(thread.await { !it.sending }.editingId)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun mismatchedReadbackAndRateLimitNeverConfirmAnEdit() = runBlocking {
        login()
        val thread = thread()
        thread.edit(9)
        thread.updateDraft("changed")
        thread.send()
        next("update_comment").reply("""{"ok":{}}""")
        next("comment").reply("""{"ok":${row()}}""")
        assertEquals(R.string.comment_edit_unconfirmed, thread.await { !it.sending }.sendError)
        thread.send()
        next("update_comment").reply("""{"err":{"code":"limited","http_status":503}}""")
        assertEquals(R.string.limited, thread.await { !it.sending }.sendError)
        thread.send()
        next("comment").reply("""{"err":{"code":"limited","http_status":503,"retry_after_ms":120000}}""")
        val limited = thread.await { it.sendLimited }
        assertEquals("changed", limited.draft)
        assertEquals("[b]Hi[/b]", limited.comments.single().body)
        assertFalse(limited.canSend)
        assertEquals(120_000L, limited.sendRetryAfterMs)
        login()
        next("comments").reply("""{"ok":[${row()}]}""")
        val reauthenticated = thread.await { it.page == 1 && it.viewerId == 7L }
        assertTrue(reauthenticated.sendLimited)
        assertTrue(reauthenticated.sendRetryAfterMs > 0)
        assertEquals("changed", reauthenticated.draft)
        thread.cancelEdit()
        thread.edit(9)
        thread.send()
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun sameViewerKeepsBothDraftsButAccountRoundTripDropsLateReadback() = runBlocking {
        login()
        val thread = thread()
        thread.updateDraft("Reply")
        thread.edit(9)
        thread.updateDraft("Correction")
        thread.send()
        next("update_comment").reply("""{"err":{"code":"auth","http_status":401}}""")
        thread.await { it.sendError == R.string.auth_error }
        login()
        next("comments").reply("""{"ok":[${row()}]}""")
        assertEquals("Correction", thread.await { it.page == 1 }.draft)
        thread.cancelEdit()
        assertEquals("Reply", thread.state.value.draft)
        thread.edit(9)
        thread.updateDraft("private")
        thread.send()
        next("update_comment").reply("""{"ok":{}}""")
        val pending = next("comment")
        login(8)
        assertEquals("", thread.state.value.draft)
        login()
        val reopened = thread(row(body = "latest"))
        pending.reply("""{"ok":${row(body = "private")}}""")
        assertEquals("latest", reopened.state.value.comments.single().body)
        assertNull(thread.state.value.editingId)
        assertTrue(calls.tryReceive().isFailure)
    }

    @Test fun closingAndReopeningPostRejectsLateEditReadback() = runBlocking {
        login()
        val thread = thread()
        thread.updateDraft("reply")
        thread.edit(9)
        thread.updateDraft("changed")
        thread.send()
        next("update_comment").reply("""{"ok":{}}""")
        val read = next("comment")
        thread.open(13)
        next("comments").reply("""{"ok":[]}""")
        thread.await { it.postId == 13L && it.page == 1 }
        thread.open(12)
        next("comments").reply("""{"ok":[${row(body = "latest")}]}""")
        thread.await { it.postId == 12L && it.page == 1 }
        read.reply("""{"ok":${row(body = "changed")}}""")
        assertEquals("latest", thread.state.value.comments.single().body)
        assertEquals("", thread.state.value.draft)
        assertNull(thread.state.value.editingId)
    }

    @Test fun unknownIdentityCannotEditEvenWhenStoredNameMatches() = runBlocking {
        verificationFails = true
        session.switchAccount(net.exyz.app.data.Credentials("reader", "key", "7"))
        val thread = thread()
        thread.await { it.viewerProblem?.signIn == true }
        assertNull(thread.state.value.viewerId)
        thread.edit(9)
        assertNull(thread.state.value.editingId)
        assertEquals("", thread.state.value.draft)
    }

    @Test fun editUsesVerifiedCreatorAndRawStickyDTextThenCancelRestoresQuotedReply() = runBlocking {
        login()
        val thread = thread(listOf(
            row(1, 8), row(2, 0), row(3, extra = ""","warning_type":"warning""""),
            row(4).replace("false", "true"), row(5), row(body = "[b]Hi[/b]\r\nthere", extra = ",\"is_sticky\":true"),
        ).joinToString())
        thread.updateDraft("Reply")
        thread.quote(1)
        val reply = thread.state.value.draft
        for (id in 1L..4L) thread.edit(id)
        assertNull(thread.state.value.editingId)
        assertEquals(reply, thread.state.value.draft)
        thread.edit(9)
        assertEquals("[b]Hi[/b]\nthere", thread.state.value.draft)
        thread.updateDraft("Unfinished change")
        thread.edit(5)
        assertEquals(9L, thread.state.value.editingId)
        assertEquals("Unfinished change", thread.state.value.draft)
        thread.cancelEdit()
        assertNull(thread.state.value.editingId)
        assertEquals(reply, thread.state.value.draft)
        assertTrue(calls.tryReceive().isFailure)
    }
}
