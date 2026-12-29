package net.exyz.app.ui.post

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Site
import net.exyz.app.state.CommentThread
import net.exyz.app.state.SiteSession
import net.exyz.app.ui.about.TestPreferencesDataStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CommentHideInteractionTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val writes = AtomicInteger()
    @After fun close() = scope.cancel()

    private fun show(locale: Locale, rejected: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val localized = context.createConfigurationContext(config)
        val visible = """{"id":3,"post_id":12,"creator_id":7,"creator_name":"Alice","body":"Private text","created_at":"2026-01-01","score":1,"is_hidden":false,"vote":0}"""
        val hidden = visible.replace("\"is_hidden\":false", "\"is_hidden\":true")
        val native = NativeClient(object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String = when {
                opJson.contains("hide_comment") -> {
                    writes.incrementAndGet()
                    if (rejected) """{"err":{"code":"denied","http_status":403}}""" else """{"ok":$hidden}"""
                }
                opJson.contains("verify") -> """{"ok":{"id":7,"name":"Alice"}}"""
                opJson.contains("comments") -> """{"ok":[$visible]}"""
                opJson.contains("settings") -> """{"ok":{"id":7,"name":"Alice"}}"""
                else -> """{"ok":{}}"""
            }
            override fun cancel(requestId: Long) = Unit
        }) { it.run() }
        val site = Site.BLEP
        val session = SiteSession(site, scope, GalleryGateway(site, native),
            PreferencesGateway(site, SettingsRepository(TestPreferencesDataStore(), scope), native))
        val thread = CommentThread(scope, CommentGateway(site, native), session.credentials::get,
            { false }, session.epoch::get, session)
        runBlocking {
            session.signIn("Alice", "key") { }
            thread.open(12)
            withTimeout(3_000) { thread.state.first { it.page == 1 } }
        }
        compose.setContent {
            CompositionLocalProvider(LocalConfiguration provides config, LocalContext provides localized, LocalResources provides localized.resources) {
                MaterialTheme {
                    val state by thread.state.collectAsState()
                    CommentSheet(state, site, true, close = {}, login = {}, thread = thread, openProfile = { _, _ -> })
                }
            }
        }
    }

    @Test fun cancelSendsNothingAndConfirmedHideConcealsBody() {
        show(Locale.ENGLISH)
        compose.onNodeWithContentDescription("Hide comment by Alice")
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Other readers will no longer see this comment. The Site keeps the comment and its history, and you cannot restore it yourself.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, writes.get())
        compose.onNodeWithText("Private text").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide comment by Alice").performClick()
        compose.onNode(hasText("Hide") and !hasContentDescription("Hide comment by Alice") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(3_000) { compose.onAllNodes(hasText("This comment is hidden.")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, writes.get())
        compose.onNodeWithText("This comment is hidden.").assertIsDisplayed()
        compose.onNodeWithText("Private text").assertDoesNotExist()
        compose.onNodeWithContentDescription("Hide comment by Alice").assertDoesNotExist()
        compose.onNodeWithContentDescription("Quote comment by Alice").assertDoesNotExist()
    }

    @Test fun chineseRejectionKeepsCommentAndAnnouncesError() {
        show(Locale.SIMPLIFIED_CHINESE, rejected = true)
        compose.onNodeWithContentDescription("隐藏 Alice 的评论").performClick()
        compose.onNodeWithText("其他读者将无法再看到此评论。站点会保留评论及其历史记录，你无法自行恢复。").assertIsDisplayed()
        compose.onNode(hasText("隐藏") and !hasContentDescription("隐藏 Alice 的评论") and hasAnyAncestor(isDialog())).performClick()
        val error = hasText("站点不允许你隐藏此评论。请检查账号和评论状态。") and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.waitUntil(3_000) { compose.onAllNodes(error).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(error).assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("Private text").assertIsDisplayed()
        assertEquals(1, writes.get())
    }
}
