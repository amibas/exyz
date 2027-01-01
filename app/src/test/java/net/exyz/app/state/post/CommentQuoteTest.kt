package net.exyz.app.state

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.R
import net.exyz.app.data.BridgeJson
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.Credentials
import net.exyz.app.model.Site
import org.junit.Assert.assertEquals
import org.junit.Test

class CommentQuoteTest {
    private var auth = Credentials("Writer", "key")
    private var epoch = 1L

    private fun CoroutineScope.thread(reply: (JsonObject) -> String): CommentThread {
        val transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                assertEquals(auth.username, username)
                assertEquals(auth.key, apiKey)
                return reply(BridgeJson.parseToJsonElement(opJson).jsonObject)
            }

            override fun cancel(requestId: Long) = Unit
        }
        val native = NativeClient(transport) { it.run() }
        return CommentThread(this, CommentGateway(Site.BLEP, native), { auth }, { false }, { epoch })
    }

    private fun row(
        id: Int,
        body: String,
        authorId: Int = 7,
        name: String = "Writer",
        hidden: Boolean = false,
        sticky: Boolean = false,
        postId: Int = 12,
    ) = """{"id":$id,"post_id":$postId,"creator_id":$authorId,"creator_name":"$name","body":${JsonPrimitive(body)},"score":1,"created_at":"2026-01-01","is_hidden":$hidden,"is_sticky":$sticky}"""

    private suspend fun CommentThread.openAndLoad(post: Long = 12) {
        open(post)
        withTimeout(2_000) { state.first { !it.loading } }
    }

    @Test
    fun validatesNormalizedUnicodeIncludingMarkupAndPrependsOnlyTheConfirmedComment() = runBlocking {
        val writes = mutableListOf<JsonObject>()
        val thread = thread { op ->
            when (op.getValue("op").jsonPrimitive.content) {
                "comments" -> """{"ok":[${row(1, "Text")}]}"""
                "create_comment" -> {
                    writes += op
                    """{"ok":${row(2, "Server text")}}"""
                }
                else -> error("unexpected operation $op")
            }
        }
        thread.openAndLoad()
        thread.updateDraft(" \r\n\t ")
        thread.send()
        val prefix = "[quote]\"Writer\":/users/7 said:\nText\n[/quote]\n\n"
        val reply = "x".repeat(10_000 - prefix.length - 3) + "\uD801\uDC00\r\nz"
        thread.updateDraft(reply + "!")
        thread.quote(1)
        assertEquals(10_001, thread.state.value.characterCount)
        thread.send()
        assertEquals(false, thread.state.value.sending)
        thread.updateDraft(thread.state.value.draft.dropLast(1))
        assertEquals(10_000, thread.state.value.characterCount)
        thread.send()
        thread.send()
        thread.quote(1)
        thread.updateDraft("late keystroke")
        val result = withTimeout(2_000) { thread.state.first { !it.sending } }
        val op = writes.single()
        assertEquals(JsonPrimitive(12), op["post_id"])
        assertEquals(JsonPrimitive(prefix + reply.replace("\r\n", "\n")), op["body"])
        assertEquals(listOf("Server text", "Text"), result.comments.map { it.body })
        assertEquals(2L, result.sentId)
        assertEquals("", result.draft)
    }

    @Test
    fun retainsDraftOnAuthRejectionOrUnconfirmedWriteAndNeverRetriesAutomatically() = runBlocking {
        for ((response, message) in listOf(
            """{"err":{"code":"auth","http_status":401}}""" to R.string.auth_error,
            """{"err":{"code":"denied","http_status":403}}""" to R.string.denied,
            """{"err":{"code":"bad_request","http_status":422}}""" to R.string.comment_rejected,
            """{"err":{"code":"network"}}""" to R.string.comment_unconfirmed,
            """{"ok":{}}""" to R.string.comment_unconfirmed,
            """{"ok":${row(0, "invalid id")}}""" to R.string.comment_unconfirmed,
            """{"ok":${row(5, "wrong post", postId = 13)}}""" to R.string.comment_unconfirmed,
        )) {
            var writes = 0
            val thread = thread { op ->
                if (op.getValue("op").jsonPrimitive.content == "comments") """{"ok":[${row(1, "Hi")}]}"""
                else {
                    writes++
                    response
                }
            }
            thread.openAndLoad()
            thread.updateDraft("Draft")
            thread.quote(1)
            val draft = thread.state.value.draft
            thread.send()
            val failed = withTimeout(2_000) { thread.state.first { !it.sending } }
            assertEquals(response, message, failed.sendError)
            assertEquals(listOf(1L), failed.comments.map { it.id })
            thread.openAndLoad()
            thread.load(reset = true)
            withTimeout(2_000) { thread.state.first { !it.loading } }
            assertEquals(draft, thread.state.value.draft)
            assertEquals(1, writes)
            thread.updateDraft("Changed")
            assertEquals("Changed", thread.state.value.draft)
        }
    }

    @Test
    fun rateLimitKeepsDraftEditableButBlocksResubmissionUntilRetryAfter() = runBlocking {
        for (status in listOf(429, 503)) {
            val thread = thread { op ->
                if (op.getValue("op").jsonPrimitive.content == "comments") """{"ok":[]}"""
                else """{"err":{"code":"limited","http_status":$status,"retry_after_ms":120000}}"""
            }
            thread.openAndLoad()
            thread.updateDraft("Reply")
            thread.send()
            withTimeout(2_000) { thread.state.first { !it.sending } }
            thread.updateDraft("Corrected reply")
            thread.send()
            assertEquals(false, thread.state.value.sending)
            assertEquals(R.string.limited, thread.state.value.sendError)
            assertEquals("Corrected reply", thread.state.value.draft)
            thread.reset()
        }
    }

    @Test
    fun staleEpochCannotSubmitEvenBeforeSessionObserverRuns() = runBlocking {
        val thread = thread { op ->
            assertEquals("comments", op.getValue("op").jsonPrimitive.content)
            """{"ok":[${row(1, "Hi")}]}"""
        }
        thread.openAndLoad()
        thread.updateDraft("Private")
        epoch++
        auth = Credentials("Other", "different")
        thread.send()
        assertEquals(false, thread.state.value.sending)
        thread.openAndLoad()
        assertEquals("", thread.state.value.draft)
        epoch++
        auth = Credentials.ANONYMOUS
        thread.openAndLoad()
        thread.quote(1)
        thread.updateDraft("Guest")
        assertEquals("", thread.state.value.draft)
    }

    @Test
    fun lateCreateCannotClearOrPrependAfterReturningToTheSamePostOrAccount() = runBlocking {
        for (switchViewer in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val thread = thread { op ->
                if (op.getValue("op").jsonPrimitive.content == "comments") """{"ok":[]}"""
                else {
                    entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    """{"ok":${row(8, "old reply")}}"""
                }
            }
            thread.openAndLoad()
            thread.updateDraft("Old draft")
            thread.send()
            withTimeout(2_000) { entered.await() }
            try {
                if (switchViewer) {
                    epoch++
                    auth = Credentials("Other", "different")
                }
                thread.openAndLoad(if (switchViewer) 12 else 13)
                assertEquals("", thread.state.value.draft)
                if (switchViewer) {
                    epoch++
                    auth = Credentials("Writer", "key")
                }
                thread.openAndLoad()
                thread.updateDraft("Fresh")
            } finally {
                release.countDown()
            }
            val pending = coroutineContext.job.children.toList()
            withTimeout(2_000) { pending.joinAll() }
            assertEquals("Fresh", thread.state.value.draft)
            assertEquals(emptyList<Long>(), thread.state.value.comments.map { it.id })
            thread.reset()
            assertEquals("", thread.state.value.draft)
        }
    }

    @Test
    fun quoteOnlyVisibleAttributedUnpinnedCommentsAndPreserveDraftBelow() = runBlocking {
        val rows = listOf(
            row(1, "Before\r\n[quote]first[quote]other[/quote]end[/quote]\r\n\r\n[quote]next[/quote]\n[b]After[/b]"),
            row(2, "pinned", sticky = true),
            row(3, "hidden", hidden = true),
            row(4, "missing", authorId = 0),
            row(5, "blank", name = " "),
        )
        val thread = thread { """{"ok":$rows}""" }
        thread.openAndLoad()
        thread.updateDraft("  My\r\nreply  ")
        for (id in 2L..6L) thread.quote(id)
        assertEquals("  My\nreply  ", thread.state.value.draft)
        thread.quote(1)
        assertEquals(
            "[quote]\"Writer\":/users/7 said:\nBefore\n[b]After[/b]\n[/quote]\n\n  My\nreply  ",
            thread.state.value.draft,
        )
    }
}
