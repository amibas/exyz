package net.exyz.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.exyz.app.NativeBridgeTransport
import net.exyz.app.NativeClient
import net.exyz.app.model.Site
import net.exyz.app.model.SitePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class GalleryGatewayTest {
    private fun unusedClient(): NativeClient = NativeClient(
        transport = object : NativeBridgeTransport {
            override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String =
                error("Unexpected native request: $opJson")

            override fun cancel(requestId: Long) = Unit
        },
        executor = Executor { it.run() },
    )

    @Test
    fun sitesWithoutAvatarsSkipAccountAndCommentAvatarRequests() = runBlocking {
        val auth = Credentials("reader", "key", "42")
        val client = unusedClient()
        for (site in listOf(Site.BLEP, Site.FLOOFGENS)) {
            val gallery = GalleryGateway(site, client)
            val comments = CommentGateway(site, client)
            for (safeOnly in listOf(false, true)) {
                assertNull(gallery.accountAvatar(auth, safeOnly))
                assertTrue(comments.avatars(setOf(42L), safeOnly).isEmpty())
            }
        }
    }

    @Test
    fun artistSuggestionsBlankInputReturnsEmptyWithoutCallingNativeBridge() = runBlocking {
        val client = unusedClient()
        for (site in Site.entries) {
            assertTrue(GalleryGateway(site, client).artistSuggestions("").isEmpty())
            assertTrue(GalleryGateway(site, client).artistSuggestions("  \t\n ").isEmpty())
        }
    }

    @Test
    fun profileUsesNumericIdentityAndPreservesUnknownCounts() = runBlocking {
        assertTrue(Site.entries.all { it.capabilities.userProfiles })
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    val op = Json.parseToJsonElement(opJson).jsonObject
                    assertEquals("user_profile", op.getValue("op").jsonPrimitive.content)
                    assertEquals("77", op.getValue("id").jsonPrimitive.content)
                    assertEquals("reader", username)
                    return "{\"ok\":{\"id\":77,\"name\":\"Canonical\",\"comment_count\":0}}"
                }
                override fun cancel(requestId: Long) = Unit
            }, executor = Executor { it.run() },
        )
        val profile = GalleryGateway(Site.E621, client).userProfile(77, Credentials("reader", "key", "4")) { true }
        assertEquals("Canonical", profile.name)
        assertNull(profile.uploadCount)
        assertEquals(0L, profile.commentCount)
        assertNull(profile.favoriteCount)
    }

    @Test
    fun publicFavoritesSendOwnerIndependentlyFromViewer() = runBlocking {
        var viewer = ""
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    val op = Json.parseToJsonElement(opJson).jsonObject
                    assertEquals("public_favorites", op.getValue("op").jsonPrimitive.content)
                    assertEquals("77", op.getValue("owner_id").jsonPrimitive.content)
                    assertEquals("2", op.getValue("page").jsonPrimitive.content)
                    viewer = username
                    return """{"ok":{"posts":[],"raw_count":40}}"""
                }
                override fun cancel(requestId: Long) = Unit
            }, executor = Executor { it.run() },
        )
        for (site in Site.entries) {
            val gateway = GalleryGateway(site, client)
            assertEquals(40, gateway.publicFavorites(77, 2, 40, Credentials.ANONYMOUS).rawCount)
            assertEquals("", viewer)
            gateway.publicFavorites(77, 2, 40, Credentials("reader", "key", "4"))
            assertEquals("reader", viewer)
        }
    }

    @Test
    fun poolsKeepCreatorIdButNeverGuessFromNames() = runBlocking {
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    val id = Json.parseToJsonElement(opJson).jsonObject.getValue("id").jsonPrimitive.content
                    val creator = if (id == "1") ",\"creator_id\":77" else ""
                    return """{"ok":{"id":$id,"name":"Series","category":"series","creator_name":"Old"$creator}}"""
                }
                override fun cancel(requestId: Long) = Unit
            }, executor = Executor { it.run() },
        )
        val gateway = GalleryGateway(Site.BLEP, client)
        assertEquals(77L, gateway.poolSummary(1, Credentials.ANONYMOUS).creatorId)
        val legacy = gateway.poolSummary(2, Credentials.ANONYMOUS)
        assertNull(legacy.creatorId)
        assertEquals("Old", legacy.creatorName)
    }

    @Test
    fun gatewaysSendTypedOperationsAndDecodeStructuredPayloads() = runBlocking {
        val operations = mutableListOf<String>()
        val client = NativeClient(
            transport = object : NativeBridgeTransport {
                override fun request(requestId: Long, siteId: String, opJson: String, username: String, apiKey: String): String {
                    val op = Json.parseToJsonElement(opJson).jsonObject
                    operations += op.getValue("op").jsonPrimitive.content
                    return when (operations.last()) {
                        "search" -> "{\"ok\":[{\"id\":5,\"preview\":\"preview.jpg\",\"sample\":\"sample.jpg\",\"original\":\"original.jpg\",\"video\":\"\",\"ext\":\"jpg\",\"width\":100,\"height\":80,\"score\":2,\"favorites\":3,\"rating\":\"s\",\"artists\":[\"artist\"],\"tags\":[\"fox\"],\"tag_groups\":[[\"artist\",1],[\"general\",1]],\"description\":\"\",\"favorited\":false,\"pool_ids\":[],\"parent_id\":null,\"child_ids\":[],\"has_notes\":false}]}"
                        "comments" -> "{\"ok\":[{\"id\":7,\"post_id\":5,\"creator_id\":4,\"creator_name\":\"Artist\",\"created_at\":\"2026-01-01\",\"score\":2,\"is_hidden\":false,\"body\":\"hello\"}]}"
                        "settings" -> "{\"ok\":{\"id\":4,\"name\":\"reader\",\"profile_about\":\"about\",\"profile_artinfo\":\"art\",\"blacklisted_tags\":\"\",\"blacklist_users\":false,\"enable_safe_mode\":true,\"comment_threshold\":0,\"hide_comments\":false,\"description_collapsed_initially\":false,\"show_post_statistics\":true}}"
                        else -> error("Unexpected operation ${operations.last()}")
                    }
                }

                override fun cancel(requestId: Long) = Unit
            },
            executor = Executor { it.run() },
        )

        val auth = Credentials("reader", "key", "4")
        val posts = GalleryGateway(Site.E621, client).search("fox", 2, 20, auth)
        val comments = CommentGateway(Site.E621, client).list(5, 1, auth)
        val preferences = PreferencesGateway(
            Site.E621,
            readLocal = { SitePreferences() },
            writeLocal = { _, _ -> error("Unexpected local write") },
            fetchRemote = { _, _ ->
                SitePreferences(id = 4, name = "reader", about = "about", artInfo = "art", safe = true)
            },
            saveRemote = { _, _, _, _ -> error("Unexpected remote save") },
        ).fetch(auth)

        assertEquals(5L, posts.single().id)
        assertEquals("Artist", comments.single().author)
        assertEquals("about", preferences.about)
        assertEquals(listOf("search", "comments"), operations)
    }
}
