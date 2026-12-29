package net.exyz.app.ui.post

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.data.CommentGateway
import net.exyz.app.data.Credentials
import net.exyz.app.data.GalleryGateway
import net.exyz.app.data.PreferencesGateway
import net.exyz.app.model.SitePreferences
import net.exyz.app.state.SiteSession
import net.exyz.app.model.Site
import net.exyz.app.state.CommentThread
import net.exyz.app.state.AccountUiState
import net.exyz.app.ui.account.AccountCredentials
import net.exyz.app.ui.navigation.AppNavigator
import net.exyz.app.ui.navigation.AppRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CommentQuoteInteractionTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val writes = AtomicInteger()
    private val navigator = AppNavigator(mutableStateListOf(AppRoute.Browse, AppRoute.PostDetail(12)))

    @After fun close() = scope.cancel()

    private fun show(locale: Locale, signedIn: Boolean = true, owner: Boolean = false,
        releaseEdit: java.util.concurrent.CountDownLatch? = null) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val localized = context.createConfigurationContext(config)
        val transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                if (opJson.contains("verify")) return """{"ok":{"id":7,"name":"Alice"}}"""
                if (opJson.contains("create_comment") || opJson.contains("update_comment")) {
                    writes.incrementAndGet()
                    releaseEdit?.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    return """{"err":{"code":"auth","http_status":401}}"""
                }
                return """{"ok":[{"id":3,"post_id":12,"creator_id":7,"creator_name":"Alice","body":"Hi","created_at":"2026-01-01","score":1,"is_hidden":false}]}"""
            }
            override fun cancel(requestId: Long) = Unit
        }
        val auth = if (signedIn) Credentials("Alice", "key") else Credentials.ANONYMOUS
        val native = NativeClient(transport) { it.run() }
        val gateway = CommentGateway(Site.BLEP, native)
        val session = if (owner) SiteSession(
            Site.BLEP, scope, GalleryGateway(Site.BLEP, native),
            PreferencesGateway(Site.BLEP, { SitePreferences() }, { _, _ -> },
                fetchRemote = { _, _ -> SitePreferences() }, saveRemote = { _, _, _, after -> after }),
        ) else null
        val thread = CommentThread(scope, gateway, { auth }, { false }, { session?.epoch?.get() ?: 1L }, session)
        runBlocking {
            session?.signIn(auth.username, auth.key) {}
            thread.open(12)
            withTimeout(3_000) { thread.state.first { !it.loading } }
        }
        compose.setContent {
            CompositionLocalProvider(LocalConfiguration provides config, LocalContext provides localized, LocalResources provides localized.resources) {
                MaterialTheme {
                    val state by thread.state.collectAsState()
                    if (navigator.current is AppRoute.PostDetail) CommentSheet(
                        state, Site.BLEP, signedIn, close = { navigator.pop() },
                        login = navigator::openLogin, thread = thread,
                        openProfile = { id, name -> navigator.openUserProfile(id, name) },
                    ) else if (navigator.current == AppRoute.Login) {
                        AccountCredentials(AccountUiState(username = "Alice", signedIn = signedIn), true,
                            login = { _, _ -> }, logout = {}, site = Site.BLEP, profile = {})
                    }
                }
            }
        }
    }

    @Test
    fun quoteFocusesEditorAndPlacesCursorAfterReplyInEnglish() {
        show(Locale.ENGLISH)
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("Reply")
        compose.onNodeWithContentDescription("Quote comment by Alice")
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        field.assertIsDisplayed().assertIsFocused().performTextInput("!")
        field.assertTextContains("[quote]\"Alice\":/users/7 said:\nHi\n[/quote]\n\nReply!")
        field.performTextReplacement("x".repeat(10_001))
        compose.onNodeWithText("10,001 / 10,000").assertIsDisplayed()
        compose.onNodeWithText("Send").assertIsNotEnabled()
    }

    @Test
    fun chineseSignInActionKeepsQuotedDraftWithoutReplayingSubmission() {
        show(Locale.SIMPLIFIED_CHINESE)
        compose.onNodeWithContentDescription("引用 Alice 的评论").performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("回复")
        compose.onNodeWithText("发送").performClick()
        val error = hasText("请检查用户名和 API Key。") and
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.waitUntil(3_000) { compose.onAllNodes(error).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(error).assertIsDisplayed()
        compose.onNodeWithText("登录").performClick()
        compose.onNodeWithText("用户名").assertIsDisplayed()
        compose.onNodeWithText("API Key").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(AppRoute.Login, navigator.current)
            navigator.pop()
        }
        compose.onNode(hasSetTextAction()).assertTextContains("[quote]\"Alice\":/users/7 said:\nHi\n[/quote]\n\n回复")
        assertEquals(1, writes.get())
    }

    @Test
    fun editFocusesRawBodyAndCancelRestoresReply() {
        show(Locale.ENGLISH, owner = true)
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("Reply")
        compose.onNodeWithContentDescription("Edit comment #3")
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        field.assertIsFocused().assertTextContains("Hi").performTextInput("!")
        compose.onNodeWithText("Editing comment #3").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsDisplayed()
        compose.onNodeWithContentDescription("Quote comment by Alice").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Hide comment by Alice").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertHeightIsAtLeast(48.dp).performClick()
        field.assertTextContains("Reply")
        compose.onNodeWithText("Send").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide comment by Alice").performClick()
        compose.onNodeWithText("Hide comment?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, writes.get())
    }

    @Test
    fun pendingSaveAllowsClosingTheSheetWithoutResubmitting() {
        val release = java.util.concurrent.CountDownLatch(1)
        try {
            show(Locale.ENGLISH, owner = true, releaseEdit = release)
            compose.onNodeWithContentDescription("Edit comment #3").performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("Correction")
            compose.onNodeWithText("Save").performClick()
            compose.waitUntil(3000) { writes.get() == 1 }
            compose.onNodeWithContentDescription("Close").performClick()
            compose.runOnIdle { assertEquals(AppRoute.Browse, navigator.current) }
            assertEquals(1, writes.get())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun chineseEditOffersLoginAndRetainsCorrectionAfterExpiry() {
        show(Locale.SIMPLIFIED_CHINESE, owner = true)
        compose.onNodeWithContentDescription("编辑评论 #3").performClick()
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("修正")
        compose.onNodeWithText("保存").performClick()
        val error = hasText("请检查用户名和 API Key。") and
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.waitUntil(3_000) { compose.onAllNodes(error).fetchSemanticsNodes().isNotEmpty() }
        field.assertTextContains("修正")
        compose.onNodeWithText("登录").assertIsDisplayed()
        assertEquals(1, writes.get())
    }

    @Test
    fun guestCanReadAndSignInButCannotQuote() {
        show(Locale.ENGLISH, signedIn = false)
        compose.onNodeWithText("Hi").assertIsDisplayed()
        compose.onNodeWithContentDescription("Quote comment by Alice").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit comment #3").assertDoesNotExist()
        compose.onNodeWithText("Sign in").performClick()
        compose.onNodeWithText("Username").assertIsDisplayed()
        assertEquals(AppRoute.Login, navigator.current)
    }
}
