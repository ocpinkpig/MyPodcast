package com.example.mypodcast.ui.detail

import com.example.mypodcast.domain.model.Episode
import com.example.mypodcast.domain.model.Podcast
import com.example.mypodcast.domain.model.TopShow
import com.example.mypodcast.domain.repository.EpisodeRepository
import com.example.mypodcast.domain.repository.PodcastRepository
import com.example.mypodcast.domain.usecase.episode.DownloadEpisodeUseCase
import com.example.mypodcast.domain.usecase.episode.GetEpisodesForPodcastUseCase
import com.example.mypodcast.domain.usecase.library.SubscribeToPodcastUseCase
import com.example.mypodcast.domain.usecase.podcast.GetPodcastDetailUseCase
import com.example.mypodcast.ui.library.FakeEpisodeAudioDownloader
import com.example.mypodcast.ui.library.FakeLibraryRepository
import com.example.mypodcast.ui.library.FakePlayerRepository
import com.example.mypodcast.ui.library.MainDispatcherRule
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PodcastDetailViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val episodes = ScriptedEpisodeRepository()
    private val viewModel by lazy {
        val library = FakeLibraryRepository(subscriptions = emptyList())
        PodcastDetailViewModel(
            getPodcastDetail = GetPodcastDetailUseCase(FakePodcastRepository()),
            getEpisodes = GetEpisodesForPodcastUseCase(episodes),
            subscribeUseCase = SubscribeToPodcastUseCase(library),
            downloadEpisodeUseCase = DownloadEpisodeUseCase(FakeEpisodeAudioDownloader(), library),
            libraryRepository = library,
            playerRepository = FakePlayerRepository()
        )
    }

    @Test
    fun consumeError_clearsAFailedRefresh() = runTest {
        episodes.onFetch = { throw IOException("feed unavailable") }
        viewModel.load(1L)
        advanceUntilIdle()
        assertEquals("feed unavailable", viewModel.uiState.value.error)

        viewModel.consumeError()

        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun load_doesNotReportAnErrorWhenAnEarlierLoadIsCancelled() = runTest {
        val slowFetch = CompletableDeferred<Unit>()
        episodes.onFetch = { id -> if (id == 1L) slowFetch.await() }
        viewModel.load(1L)
        advanceUntilIdle()

        viewModel.load(2L)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.error)
        assertEquals(2L, viewModel.uiState.value.podcast?.id)
        assertFalse(viewModel.uiState.value.isLoading)
    }
}

private class FakePodcastRepository : PodcastRepository {
    override suspend fun getDetail(podcastId: Long) = Podcast(
        id = podcastId,
        title = "Podcast $podcastId",
        artworkUrl = "",
        artistName = "Artist",
        feedUrl = "https://example.com/$podcastId.xml",
        description = null,
        genres = emptyList(),
        episodeCount = 0
    )

    override suspend fun search(query: String): List<Podcast> = emptyList()
    override suspend fun getFeatured(category: String): List<Podcast> = emptyList()
    override fun observePodcast(podcastId: Long): Flow<Podcast?> = flowOf(null)
}

private class ScriptedEpisodeRepository : EpisodeRepository {
    var onFetch: suspend (Long) -> Unit = {}

    override suspend fun fetchEpisodesForPodcast(podcastId: Long, feedUrl: String): List<Episode> {
        onFetch(podcastId)
        return emptyList()
    }

    override fun observeEpisodesForPodcast(podcastId: Long): Flow<List<Episode>> = flowOf(emptyList())
    override suspend fun getEpisode(guid: String): Episode? = null
    override suspend fun getLastUnfinishedPlayback(): Episode? = null
    override suspend fun updateProgress(guid: String, positionMs: Long, isPlayed: Boolean) = Unit
    override suspend fun updateFavorite(guid: String, isFavorite: Boolean) = Unit
    override fun observeFavoriteEpisodes(): Flow<List<Episode>> = flowOf(emptyList())
    override fun observeHistoryEpisodes(): Flow<List<Episode>> = flowOf(emptyList())
    override suspend fun touchLastPlayed(guid: String, ts: Long) = Unit
    override fun observeNewEpisodeCounts(threshold: Long): Flow<Map<Long, Int>> = flowOf(emptyMap())
    override fun observeTopShows(limit: Int): Flow<List<TopShow>> = flowOf(emptyList())
}
