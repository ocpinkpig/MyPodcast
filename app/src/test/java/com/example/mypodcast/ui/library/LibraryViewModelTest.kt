package com.example.mypodcast.ui.library

import com.example.mypodcast.data.download.EpisodeAudioDownloader
import com.example.mypodcast.domain.model.Episode
import com.example.mypodcast.domain.model.Podcast
import com.example.mypodcast.domain.model.SavedMoment
import com.example.mypodcast.domain.model.TopShow
import com.example.mypodcast.domain.repository.EpisodeRepository
import com.example.mypodcast.domain.repository.LibraryRepository
import com.example.mypodcast.domain.repository.PlayerRepository
import com.example.mypodcast.domain.repository.SavedMomentRepository
import com.example.mypodcast.domain.usecase.episode.DownloadEpisodeUseCase
import com.example.mypodcast.domain.usecase.library.GetLibraryUseCase
import junit.framework.TestCase.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.RunWith
import org.junit.runner.Description
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun newEpisodeCounts_areExposedFromRepositoryFlow() = runTest {
        val podcast = podcast(id = 1L)
        val libraryRepository = FakeLibraryRepository(listOf(podcast))
        val episodeRepository = FakeEpisodeRepository(
            existingEpisodes = mapOf(1L to listOf(episode("existing", 1L))),
            fetchedEpisodes = emptyMap(),
            newEpisodeCounts = mapOf(1L to 2)
        )
        val viewModel = LibraryViewModel(
            getLibrary = GetLibraryUseCase(libraryRepository),
            libraryRepository = libraryRepository,
            episodeRepository = episodeRepository,
            savedMomentRepository = FakeSavedMomentRepository(),
            downloadEpisodeUseCase = downloadEpisodeUseCase(libraryRepository),
            playerRepository = FakePlayerRepository()
        )
        advanceUntilIdle()

        assertEquals(mapOf(1L to 2), viewModel.uiState.value.newEpisodeCounts)
    }

    @Test
    fun latestEpisodePublishedAtByPodcastId_usesNewestSubscribedEpisodePerPodcast() = runTest {
        val firstPodcast = podcast(id = 1L)
        val secondPodcast = podcast(id = 2L)
        val libraryRepository = FakeLibraryRepository(listOf(firstPodcast, secondPodcast))
        val episodeRepository = FakeEpisodeRepository(
            existingEpisodes = mapOf(
                1L to listOf(
                    episode("older", 1L).copy(publishedAt = 1_000L),
                    episode("newer", 1L).copy(publishedAt = 3_000L)
                ),
                2L to listOf(
                    episode("only", 2L).copy(publishedAt = 2_000L)
                )
            ),
            fetchedEpisodes = emptyMap()
        )
        val viewModel = LibraryViewModel(
            getLibrary = GetLibraryUseCase(libraryRepository),
            libraryRepository = libraryRepository,
            episodeRepository = episodeRepository,
            savedMomentRepository = FakeSavedMomentRepository(),
            downloadEpisodeUseCase = downloadEpisodeUseCase(libraryRepository),
            playerRepository = FakePlayerRepository()
        )
        advanceUntilIdle()

        assertEquals(
            mapOf(
                1L to 3_000L,
                2L to 2_000L
            ),
            viewModel.uiState.value.latestEpisodePublishedAtByPodcastId
        )
    }

    @Test
    fun formatUpdatedAgo_returnsCompactRelativeLabels() {
        val now = 2_000_000_000_000L

        assertEquals("Updated just now", formatUpdatedAgo(now - 30_000L, now))
        assertEquals("Updated 30m ago", formatUpdatedAgo(now - 30 * 60_000L, now))
        assertEquals("Updated 6h ago", formatUpdatedAgo(now - 6 * 60 * 60_000L, now))
        assertEquals("Updated 1d ago", formatUpdatedAgo(now - 24 * 60 * 60_000L, now))
        assertEquals("Updated 2w ago", formatUpdatedAgo(now - 14 * 24 * 60 * 60_000L, now))
        assertEquals("Updated 3mo ago", formatUpdatedAgo(now - 90 * 24 * 60 * 60_000L, now))
        assertEquals("Updated 1y ago", formatUpdatedAgo(now - 365 * 24 * 60 * 60_000L, now))
        assertEquals("Updated just now", formatUpdatedAgo(now + 60_000L, now))
        assertEquals("", formatUpdatedAgo(0L, now))
    }

    @Test
    fun searchResults_includeMatchingSubscriptionsAndDownloads() = runTest {
        val podcast = podcast(id = 1L).copy(title = "Daily Tech", artistName = "Studio")
        val download = episode("daily-download", 2L).copy(title = "Daily Download")
        val libraryRepository = FakeLibraryRepository(
            subscriptions = listOf(podcast),
            downloads = listOf(download)
        )
        val viewModel = LibraryViewModel(
            getLibrary = GetLibraryUseCase(libraryRepository),
            libraryRepository = libraryRepository,
            episodeRepository = FakeEpisodeRepository(
                existingEpisodes = emptyMap(),
                fetchedEpisodes = emptyMap()
            ),
            savedMomentRepository = FakeSavedMomentRepository(),
            downloadEpisodeUseCase = downloadEpisodeUseCase(libraryRepository),
            playerRepository = FakePlayerRepository()
        )
        advanceUntilIdle()

        viewModel.openSearch()
        viewModel.onSearchQueryChange("daily")

        assertEquals(
            listOf(
                LibrarySearchResult.Subscription(podcast),
                LibrarySearchResult.Download(download)
            ),
            viewModel.uiState.value.searchResults
        )
    }

    @Test
    fun closeSearch_clearsQueryAndResults() = runTest {
        val podcast = podcast(id = 1L).copy(title = "Daily Tech")
        val libraryRepository = FakeLibraryRepository(listOf(podcast))
        val viewModel = LibraryViewModel(
            getLibrary = GetLibraryUseCase(libraryRepository),
            libraryRepository = libraryRepository,
            episodeRepository = FakeEpisodeRepository(
                existingEpisodes = emptyMap(),
                fetchedEpisodes = emptyMap()
            ),
            savedMomentRepository = FakeSavedMomentRepository(),
            downloadEpisodeUseCase = downloadEpisodeUseCase(libraryRepository),
            playerRepository = FakePlayerRepository()
        )
        advanceUntilIdle()

        viewModel.openSearch()
        viewModel.onSearchQueryChange("daily")
        viewModel.closeSearch()

        assertEquals(false, viewModel.uiState.value.isSearchActive)
        assertEquals("", viewModel.uiState.value.searchQuery)
        assertEquals(emptyList<LibrarySearchResult>(), viewModel.uiState.value.searchResults)
    }

    @Test
    fun searchResults_includeNonDownloadedEpisodesFromSubscribedPodcasts() = runTest {
        val podcast = podcast(id = 1L).copy(title = "Daily Tech")
        val episode = episode("ai-news", 1L).copy(title = "AI News Roundup")
        val libraryRepository = FakeLibraryRepository(subscriptions = listOf(podcast))
        val viewModel = LibraryViewModel(
            getLibrary = GetLibraryUseCase(libraryRepository),
            libraryRepository = libraryRepository,
            episodeRepository = FakeEpisodeRepository(
                existingEpisodes = mapOf(1L to listOf(episode)),
                fetchedEpisodes = emptyMap()
            ),
            savedMomentRepository = FakeSavedMomentRepository(),
            downloadEpisodeUseCase = downloadEpisodeUseCase(libraryRepository),
            playerRepository = FakePlayerRepository()
        )
        advanceUntilIdle()

        viewModel.openSearch()
        viewModel.onSearchQueryChange("roundup")

        assertEquals(
            listOf(LibrarySearchResult.Download(episode)),
            viewModel.uiState.value.searchResults
        )
        assertEquals(emptySet<String>(), viewModel.uiState.value.downloadedGuids)
    }

    @Test
    fun refreshSubscriptions_namesTheShowsThatFailed() = runTest {
        val viewModel = viewModelWithFailures(showCount = 3, failing = setOf(2L))

        viewModel.refreshSubscriptions()
        advanceUntilIdle()

        assertEquals("Couldn't refresh Podcast 2", viewModel.uiState.value.refreshMessage)
        assertEquals(false, viewModel.uiState.value.isRefreshingSubscriptions)

        viewModel.consumeRefreshMessage()
        assertEquals(null, viewModel.uiState.value.refreshMessage)
    }

    @Test
    fun refreshSubscriptions_showsNoMessageWhenEverythingRefreshes() = runTest {
        val viewModel = viewModelWithFailures(showCount = 2, failing = emptySet())

        viewModel.refreshSubscriptions()
        advanceUntilIdle()

        assertEquals(null, viewModel.uiState.value.refreshMessage)
    }

    @Test
    fun refreshSubscriptions_shortensLongFailureLists() = runTest {
        val two = viewModelWithFailures(showCount = 2, failing = setOf(1L, 2L))
        val four = viewModelWithFailures(showCount = 4, failing = setOf(1L, 2L, 3L, 4L))

        two.refreshSubscriptions()
        four.refreshSubscriptions()
        advanceUntilIdle()

        assertEquals("Couldn't refresh Podcast 1 and Podcast 2", two.uiState.value.refreshMessage)
        assertEquals("Couldn't refresh Podcast 1, Podcast 2 and 2 more", four.uiState.value.refreshMessage)
    }

    private fun kotlinx.coroutines.test.TestScope.viewModelWithFailures(
        showCount: Int,
        failing: Set<Long>
    ): LibraryViewModel {
        val libraryRepository = FakeLibraryRepository((1L..showCount).map { podcast(it) })
        return LibraryViewModel(
            getLibrary = GetLibraryUseCase(libraryRepository),
            libraryRepository = libraryRepository,
            episodeRepository = FakeEpisodeRepository(
                existingEpisodes = emptyMap(),
                fetchedEpisodes = emptyMap(),
                failingPodcastIds = failing
            ),
            savedMomentRepository = FakeSavedMomentRepository(),
            downloadEpisodeUseCase = downloadEpisodeUseCase(libraryRepository),
            playerRepository = FakePlayerRepository()
        ).also { advanceUntilIdle() }
    }

    private fun podcast(id: Long) = Podcast(
        id = id,
        title = "Podcast $id",
        artworkUrl = "https://example.com/$id.jpg",
        artistName = "Artist",
        feedUrl = "https://example.com/$id.xml",
        description = null,
        genres = emptyList(),
        episodeCount = 0
    )

    private fun episode(guid: String, podcastId: Long) = Episode(
        guid = guid,
        podcastId = podcastId,
        title = "Episode $guid",
        description = null,
        audioUrl = "https://example.com/$guid.mp3",
        artworkUrl = null,
        publishedAt = 0L,
        durationSeconds = 60,
        fileSizeBytes = 1_024L
    )

    private fun downloadEpisodeUseCase(libraryRepository: LibraryRepository): DownloadEpisodeUseCase =
        DownloadEpisodeUseCase(
            downloader = FakeEpisodeAudioDownloader(),
            libraryRepository = libraryRepository
        )
}

internal class FakeEpisodeAudioDownloader : EpisodeAudioDownloader {
    override suspend fun download(
        episodeGuid: String,
        audioUrl: String,
        expectedFileSizeBytes: Long,
        onProgress: (Int) -> Unit
    ): File = throw UnsupportedOperationException("Not used in these tests")
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    private val dispatcher: TestDispatcher = StandardTestDispatcher()
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

internal class FakeLibraryRepository(
    subscriptions: List<Podcast>,
    downloads: List<Episode> = emptyList()
) : LibraryRepository {
    private val subscriptionsFlow = MutableStateFlow(subscriptions)
    private val downloadsFlow = MutableStateFlow(downloads)

    override suspend fun subscribe(podcastId: Long) = Unit
    override suspend fun unsubscribe(podcastId: Long) = Unit
    override fun observeSubscriptions(): Flow<List<Podcast>> = subscriptionsFlow
    override fun observeIsSubscribed(podcastId: Long): Flow<Boolean> = flowOf(false)
    override fun observeDownloadedEpisodes(): Flow<List<Episode>> = downloadsFlow
    override fun observeIsDownloaded(episodeGuid: String): Flow<Boolean> = flowOf(false)
    override suspend fun saveDownload(
        episodeGuid: String,
        podcastId: Long,
        localPath: String,
        sizeBytes: Long
    ) = Unit
    override suspend fun deleteDownload(episodeGuid: String) = Unit
    override suspend fun cleanupOrphanedFiles() = Unit
    override suspend fun getDownloadedFilePath(episodeGuid: String): String? = null
    override suspend fun getPodcastLanguage(podcastId: Long): String? = null
    override fun observeTranscriptStatuses(): Flow<Map<String, com.example.mypodcast.domain.model.TranscriptStatus>> =
        flowOf(emptyMap())
    override suspend fun setTranscriptStatus(
        episodeGuid: String,
        status: com.example.mypodcast.domain.model.TranscriptStatus
    ) = Unit
}

private class FakeEpisodeRepository(
    private val existingEpisodes: Map<Long, List<Episode>>,
    private val fetchedEpisodes: Map<Long, List<Episode>>,
    private val newEpisodeCounts: Map<Long, Int> = emptyMap(),
    private val failingPodcastIds: Set<Long> = emptySet()
) : EpisodeRepository {
    override suspend fun fetchEpisodesForPodcast(podcastId: Long, feedUrl: String): List<Episode> {
        if (podcastId in failingPodcastIds) throw IOException("feed unavailable")
        return fetchedEpisodes[podcastId].orEmpty()
    }

    override fun observeEpisodesForPodcast(podcastId: Long): Flow<List<Episode>> =
        flowOf(existingEpisodes[podcastId].orEmpty())

    override suspend fun getEpisode(guid: String): Episode? = null
    override suspend fun getLastUnfinishedPlayback(): Episode? = null
    override suspend fun updateProgress(guid: String, positionMs: Long, isPlayed: Boolean) = Unit
    override suspend fun updateFavorite(guid: String, isFavorite: Boolean) = Unit
    override fun observeFavoriteEpisodes(): Flow<List<Episode>> = flowOf(emptyList())
    override fun observeHistoryEpisodes(): Flow<List<Episode>> = flowOf(emptyList())
    override suspend fun touchLastPlayed(guid: String, ts: Long) = Unit
    override fun observeNewEpisodeCounts(threshold: Long): Flow<Map<Long, Int>> =
        flowOf(newEpisodeCounts)
    override fun observeTopShows(limit: Int): Flow<List<TopShow>> = flowOf(emptyList())
}

private class FakeSavedMomentRepository(
    private val moments: List<SavedMoment> = emptyList()
) : SavedMomentRepository {
    override fun observeSavedMoments(): Flow<List<SavedMoment>> = flowOf(moments)
    override fun observeHasSavedMoments(episodeGuid: String): Flow<Boolean> = flowOf(false)

    override suspend fun saveMoment(
        episode: Episode,
        positionMs: Long,
        clipStartMs: Long,
        clipEndMs: Long,
        transcriptText: String?
    ) = Unit

    override suspend fun deleteMoment(id: Long) = Unit
}

internal class FakePlayerRepository : PlayerRepository {
    override val playerState: StateFlow<com.example.mypodcast.domain.model.PlayerState> =
        MutableStateFlow(com.example.mypodcast.domain.model.PlayerState())

    override fun play(episode: Episode) = Unit
    override fun prepare(episode: Episode) = Unit
    override fun pause() = Unit
    override fun resume() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun skipForward(seconds: Int) = Unit
    override fun skipBack(seconds: Int) = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun setSleepTimer(minutes: Int) = Unit
    override fun cancelSleepTimer() = Unit
    override fun setFavorite(guid: String, isFavorite: Boolean) = Unit
    override fun enqueue(episode: Episode) = Unit
    override fun enqueueNext(episode: Episode) = Unit
    override fun removeFromQueue(guid: String) = Unit
    override fun clearQueue() = Unit
    override fun skipToQueueItem(guid: String) = Unit
    override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
    override fun release() = Unit
}
