package net.exyz.app.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistSuggestionControllerTest {
    @Test
    fun blankInputClearsWithoutLoading() = runBlocking {
        val requested = mutableListOf<String>()
        val controller = ArtistSuggestionController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            load = { prefix, _ ->
                requested += prefix
                listOf("artist_one")
            },
        )
        controller.suggest("  \t ")
        assertTrue(controller.suggestions.value.isEmpty())
        assertTrue(requested.isEmpty())
        assertFalse(controller.loading.value)
    }

    @Test
    fun debouncesAndKeepsOnlyLatestEligibleUnsubscribedSuggestions() = runBlocking {
        val requested = mutableListOf<String>()
        val controller = ArtistSuggestionController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            debounceMs = 20L,
            subscribed = { setOf("taken_artist") },
            load = { prefix, _ ->
                requested += prefix
                listOf(
                    "${prefix}_one",
                    "unknown_artist",
                    "anonymous_artist",
                    "rating:s",
                    "-excluded",
                    "taken_artist",
                )
            },
        )
        controller.suggest("a")
        controller.suggest("  Artist Prefix ")
        delay(80L)
        assertEquals(listOf("artist_prefix"), requested)
        assertEquals(listOf("artist_prefix_one"), controller.suggestions.value)
        assertFalse(controller.loading.value)
    }

    @Test
    fun newPrefixImmediatelyClearsStaleSuggestionsWhileDebouncing() = runBlocking {
        val controller = ArtistSuggestionController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            debounceMs = 30L,
            load = { prefix, _ -> listOf("${prefix}_artist") },
        )
        controller.suggest("first")
        delay(80L)
        assertEquals(listOf("first_artist"), controller.suggestions.value)

        controller.suggest("second")
        assertTrue(controller.suggestions.value.isEmpty())
        assertTrue(controller.loading.value)

        delay(80L)
        assertEquals(listOf("second_artist"), controller.suggestions.value)
        assertFalse(controller.loading.value)
    }

    @Test
    fun newInputCancelsInFlightLookupAndDiscardsStaleSuggestions() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var firstCurrent: (() -> Boolean)? = null
        val controller = ArtistSuggestionController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            debounceMs = 0L,
            load = { prefix, isCurrent ->
                if (prefix == "first") {
                    firstCurrent = isCurrent
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                    listOf("first_artist")
                } else {
                    listOf("second_artist")
                }
            },
        )
        controller.suggest("first")
        firstStarted.await()
        assertTrue(controller.loading.value)
        controller.suggest("second")
        delay(50L)
        assertFalse(firstCurrent?.invoke() ?: true)
        assertEquals(listOf("second_artist"), controller.suggestions.value)
        releaseFirst.complete(Unit)
        delay(20L)
        assertEquals(listOf("second_artist"), controller.suggestions.value)
        assertFalse(controller.loading.value)
    }

    @Test
    fun clearCancelsLookupAndEmptiesSuggestions() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller = ArtistSuggestionController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            debounceMs = 0L,
            load = { _, _ ->
                started.complete(Unit)
                release.await()
                listOf("artist_one")
            },
        )
        controller.suggest("artist")
        started.await()
        controller.clear()
        assertTrue(controller.suggestions.value.isEmpty())
        assertFalse(controller.loading.value)
        release.complete(Unit)
        delay(20L)
        assertTrue(controller.suggestions.value.isEmpty())
    }

    @Test
    fun lookupFailureClearsLoadingAndSuggestions() = runBlocking {
        val controller = ArtistSuggestionController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            debounceMs = 0L,
            load = { _, _ -> throw java.io.IOException("network") },
        )
        controller.suggest("artist")
        delay(20L)
        assertTrue(controller.suggestions.value.isEmpty())
        assertFalse(controller.loading.value)
    }
}
