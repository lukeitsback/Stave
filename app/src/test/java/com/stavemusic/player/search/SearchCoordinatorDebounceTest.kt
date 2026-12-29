package com.stavemusic.player.search

import com.stavemusic.player.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SearchCoordinatorDebounceTest {

    @Test
    fun debounceConstant_matchesGeminiSpec450Ms() {
        assertEquals(450L, SearchCoordinator.SEARCH_DEBOUNCE_MS)
    }

    @Test
    fun rapidTyping_debouncesIntermediateQueriesAndRunsOnlyFinalQuery() = runTest {
        val dispatchedQueries = CopyOnWriteArrayList<String>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinatorScope = TestScope(dispatcher)
        val coordinator = SearchCoordinator(
            scope = coordinatorScope,
            getLocalTracks = { emptyList() },
            getLocalAlbums = { emptyList() },
            isAlbumSaved = { false },
            onAlbumSavedUpdated = {},
            prewarmTracks = { _, _ -> },
            debounceMs = SearchCoordinator.SEARCH_DEBOUNCE_MS,
            remoteSearchHandler = { query, _ ->
                dispatchedQueries.add(query)
            },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        coordinator.setQueryText("b")
        coordinatorScope.advanceTimeBy(150L)
        coordinator.setQueryText("bl")
        coordinatorScope.advanceTimeBy(150L)
        coordinator.setQueryText("bla")
        coordinatorScope.advanceTimeBy(200L)
        // Ancora sotto i 450ms dall'ultimo tasto: nessuna query remota emessa
        assertTrue("Nessuna ricerca deve partire prima dei 450ms di dwell", dispatchedQueries.isEmpty())

        coordinator.setQueryText("blanco")
        coordinatorScope.advanceTimeBy(500L)
        coordinatorScope.advanceUntilIdle()

        assertEquals(listOf("blanco"), dispatchedQueries.toList())
        coordinator.shutdown()
    }

    @Test
    fun executeSearch_cancelsPreviousInFlightSearch() = runTest {
        val cancelledCount = AtomicInteger(0)
        val completedQueries = CopyOnWriteArrayList<String>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinatorScope = TestScope(dispatcher)
        val coordinator = SearchCoordinator(
            scope = coordinatorScope,
            getLocalTracks = {
                listOf(Track(id = "t1", title = "Second Song", artist = "Artist", album = "Album", durationSeconds = 180, coverUrl = ""))
            },
            getLocalAlbums = { emptyList() },
            isAlbumSaved = { false },
            onAlbumSavedUpdated = {},
            prewarmTracks = { _, _ -> },
            debounceMs = SearchCoordinator.SEARCH_DEBOUNCE_MS,
            remoteSearchHandler = { query, _ ->
                try {
                    if (query == "first") {
                        delay(5_000L)
                    } else {
                        delay(50L)
                    }
                    completedQueries.add(query)
                } catch (e: CancellationException) {
                    cancelledCount.incrementAndGet()
                    throw e
                }
            },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        coordinator.executeSearch("first")
        coordinatorScope.advanceTimeBy(100L)
        coordinator.executeSearch("second")
        coordinatorScope.advanceUntilIdle()

        assertEquals(listOf("second"), completedQueries.toList())
        assertTrue("La ricerca obsoleta 'first' deve essere cancellata", cancelledCount.get() >= 1)
        coordinator.shutdown()
    }
}
