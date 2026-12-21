package net.exyz.app.ui.gallery

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.room3.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.exyz.app.R
import net.exyz.app.data.AppDatabase
import net.exyz.app.data.BookmarkRepository
import net.exyz.app.data.RoomBookmarkStore
import net.exyz.app.model.ActionPlacement
import net.exyz.app.model.BookmarkFolder
import net.exyz.app.model.BookmarkLibrarySnapshot
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.PostBookmark
import net.exyz.app.model.Site
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.ui.pools.savedPoolPost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class BookmarkFoldersTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val repository = BookmarkRepository(RoomBookmarkStore(database.bookmarkDao(), database.bookmarkFolderDao()), Site.E621)
    private val studies = BookmarkFolder(Site.E621, "studies", "Studies", 10)
    private val first = savedPoolPost(71)
    private val second = savedPoolPost(72)
    private fun label(resource: Int) = context.getString(resource)

    @After
    fun closeDatabase() = database.close()

    @Test
    fun filtersAndFolderDialogsPreservePostsWhenTheSelectedFolderIsDeleted() {
        setBookmarks(firstFolder = studies.folderId)
        compose.onNodeWithText("#71").assertIsDisplayed()
        compose.onNodeWithText("#72").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.bookmark_uncategorized)).performClick()
        compose.onNodeWithText("#71").assertDoesNotExist()
        compose.onNodeWithText("#72").assertIsDisplayed()
        compose.onNodeWithText(studies.name).performClick()
        compose.onNodeWithText("#71").assertIsDisplayed()
        compose.onNodeWithText("#72").assertDoesNotExist()

        compose.onNodeWithText(label(R.string.bookmark_new_folder)).performClick()
        compose.onNodeWithTag("bookmark_folder_submit").performClick()
        awaitText(label(R.string.bookmark_folder_blank))
        compose.onNodeWithTag("bookmark_folder_name").performTextInput("  studies  ")
        compose.onNodeWithTag("bookmark_folder_submit").performClick()
        awaitText(label(R.string.bookmark_folder_duplicate))
        compose.onNodeWithTag("bookmark_folder_name").performTextReplacement("References")
        compose.onNodeWithTag("bookmark_folder_submit").performClick()
        awaitText("References")

        compose.onNodeWithText(label(R.string.bookmark_rename)).performClick()
        compose.onNodeWithTag("bookmark_folder_name").performTextReplacement("Sketches")
        compose.onNodeWithTag("bookmark_folder_submit").performClick()
        awaitText("Sketches")
        compose.onNodeWithText(label(R.string.bookmark_delete)).performClick()
        compose.onNodeWithText(context.getString(R.string.bookmark_folder_delete_hint, "Sketches")).assertIsDisplayed()
        compose.onNodeWithTag("bookmark_delete_confirm").performClick()
        awaitText("#72")
        compose.onNodeWithText(label(R.string.bookmark_all)).assertIsSelected()
        compose.onNodeWithText("#71").assertIsDisplayed()
        val snapshot = runBlocking { repository.readSnapshot() }
        assertEquals(listOf("References"), snapshot.folders.map { it.name })
        assertNull(snapshot.bookmarks.first { it.post.id == first.id }.folderId)
    }

    @Test
    fun selectionCanBeCancelledAndMultipleBookmarksMoveTogether() {
        setBookmarks(firstFolder = null)
        compose.onNodeWithText(label(R.string.bookmark_select)).performClick()
        compose.onNodeWithTag("bookmark_select_71").performClick().assertIsOn()
        compose.onNodeWithText(label(R.string.cancel)).performClick()
        compose.onNodeWithTag("bookmark_select_71").assertDoesNotExist()

        compose.onNodeWithText(label(R.string.bookmark_select)).performClick()
        compose.onNodeWithText(label(R.string.bookmark_select_all)).performClick()
        compose.onNodeWithTag("bookmark_select_71").assertIsOn()
        compose.onNodeWithTag("bookmark_select_72").assertIsOn()
        compose.onNodeWithTag("bookmark_select_72").performClick().assertIsOff()
        compose.onNodeWithTag("bookmark_select_72").performClick().assertIsOn()
        compose.onNodeWithText(label(R.string.bookmark_move)).performClick()
        compose.onNode(hasText(studies.name) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { repository.folderByPostId.value.values.count { it == studies.folderId } == 2 }
        compose.onNodeWithText(studies.name).performClick()
        compose.onNodeWithText("#71").assertIsDisplayed()
        compose.onNodeWithText("#72").assertIsDisplayed()

        compose.onNodeWithTag("bookmark_move_71").performClick()
        compose.onNode(hasText(label(R.string.bookmark_uncategorized)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { repository.folderByPostId.value[first.id] == null }
        compose.onNodeWithText("#71").assertDoesNotExist()
        compose.onNodeWithText("#72").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.bookmark_uncategorized)).performClick()
        compose.onNodeWithText("#71").assertIsDisplayed()
    }

    @Test
    fun bookmarkStarTapsImmediatelyAndLongPressCreatesAndAssignsFolder() {
        runBlocking { repository.replaceSnapshot(BookmarkLibrarySnapshot(Site.E621, listOf(studies))) }
        var saved by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                val folders by repository.folders.collectAsState()
                var picker by remember { mutableStateOf(false) }
                PostListRow(
                    post = first, saved = saved, rank = null,
                    display = GalleryDisplaySettings(bookmarkPlacement = ActionPlacement.TITLE),
                    favoritePending = false, showStats = false, enabled = true, open = {}, favorite = {},
                    bookmark = {
                        saved = !saved
                        repository.toggleBookmark(first)
                    },
                    chooseBookmarkFolder = { picker = true },
                )
                if (picker) BookmarkFolderPicker(
                    folders, stringResource(R.string.bookmark_choose_folder), { picker = false }, repository::createFolder,
                ) { folderId -> repository.bookmarkInFolder(first, folderId).also { saved = it } }
            }
        }
        compose.onNodeWithContentDescription(label(R.string.save)).performClick()
        compose.onNodeWithContentDescription(label(R.string.unsave)).assertIsDisplayed()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertNull(runBlocking { repository.readSnapshot().bookmarks.single().folderId })
        compose.onNodeWithContentDescription(label(R.string.unsave)).performClick()
        compose.onNodeWithContentDescription(label(R.string.save)).performTouchInput { longClick() }
        compose.onNodeWithText(label(R.string.bookmark_uncategorized)).assertIsDisplayed()
        compose.onNodeWithText(studies.name).assertIsDisplayed()
        assertEquals(emptyList<PostBookmark>(), runBlocking { repository.readSnapshot().bookmarks })
        compose.onNodeWithText(label(R.string.bookmark_new_folder)).performClick()
        compose.onNodeWithTag("bookmark_folder_name").performTextInput("New studies")
        compose.onNodeWithTag("bookmark_folder_submit").performClick()
        compose.waitUntil(5_000) { repository.folderByPostId.value[first.id] != null }
        val snapshot = runBlocking { repository.readSnapshot() }
        assertEquals(snapshot.folders.single { it.name == "New studies" }.folderId, snapshot.bookmarks.single().folderId)
    }

    @Test
    fun aFailedFolderChoiceOrCreationLeavesTheDialogDismissable() {
        compose.setContent {
            MaterialTheme {
                var open by remember { mutableStateOf(true) }
                if (open) BookmarkFolderPicker(
                    listOf(studies), stringResource(R.string.bookmark_choose_folder), { open = false },
                    createFolder = { throw IOException("folder storage unavailable") },
                    choose = { throw IOException("bookmark storage unavailable") },
                )
            }
        }
        compose.onNodeWithText(studies.name).performClick()
        awaitText(label(R.string.generic_error))
        compose.onNodeWithText(label(R.string.cancel)).assertIsEnabled()
        compose.onNodeWithText(label(R.string.bookmark_new_folder)).performClick()
        compose.onNodeWithTag("bookmark_folder_name").performTextInput("New folder")
        compose.onNodeWithTag("bookmark_folder_submit").performClick()
        awaitText(label(R.string.generic_error))
        compose.onNodeWithText(label(R.string.cancel)).assertIsEnabled().performClick()
        compose.onNodeWithText(label(R.string.cancel)).assertIsEnabled().performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    private fun setBookmarks(firstFolder: String?) {
        val posts = listOf(first, second)
        runBlocking {
            repository.replaceSnapshot(BookmarkLibrarySnapshot(
                Site.E621, listOf(studies), listOf(PostBookmark(first, firstFolder), PostBookmark(second)),
            ))
        }
        compose.setContent {
            MaterialTheme {
                val folders by repository.folders.collectAsState()
                val assignments by repository.folderByPostId.collectAsState()
                var picker by remember { mutableStateOf<Long?>(null) }
                Column(Modifier.fillMaxSize()) {
                    BookmarkPostsContent(
                        state = rememberBookmarkPostsState(Site.E621), folders = folders, assignments = assignments,
                        posts = posts, contentFiltered = false, grid = rememberPostGridScrollStates(),
                        display = GalleryDisplaySettings(layoutMode = GalleryLayoutMode.LIST, titleMode = ThumbnailTitleMode.ID),
                        showStats = false, pendingFavorites = emptySet(), open = {}, bookmark = {}, favorite = {},
                        chooseFolder = { picker = it.id }, createFolder = repository::createFolder,
                        renameFolder = repository::renameFolder, deleteFolder = repository::deleteFolder,
                        moveBookmarks = repository::moveBookmarks,
                    )
                }
                picker?.let { id ->
                    BookmarkFolderPicker(folders, stringResource(R.string.bookmark_move_to_folder), { picker = null }) {
                        repository.moveBookmark(id, it)
                    }
                }
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
